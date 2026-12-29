package vn.nhom05.auction.auction;

import vn.nhom05.auction.cluster.LogEntry;
import vn.nhom05.auction.common.Message;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sổ đấu giá trong bộ nhớ, được dựng lại hoàn toàn từ nhật ký.
 *
 * apply() là nơi DUY NHẤT thay đổi trạng thái. Nó chỉ dựa vào nội dung nhật ký, không đọc đồng hồ hay số
 * ngẫu nhiên, nên mọi server áp dụng cùng nhật ký sẽ ra cùng giá và cùng người thắng.
 */
public final class AuctionBook {
    public static final int MAX_OPEN_PER_SELLER = 20;
    public record User(String name, String salt, String hash, String role) { }
    public record Bid(String user, long amount, long ts, long index) { }

    public interface Listener {
        /** @param kind NEW, BID, EXTENDED, ENDED hoặc CANCELLED */
        void onChange(String kind, Auction before, Auction after);
    }

    private final Map<String, User> users = new ConcurrentHashMap<>();
    private final Map<String, Auction> auctions = new ConcurrentHashMap<>();
    private final Map<String, List<Bid>> bids = new ConcurrentHashMap<>();
    private final Map<String, Long> stateChangedAt = new ConcurrentHashMap<>();
    /** Kết quả của các lệnh đã xử lý, để client gửi lại sau sự cố không bị tính hai lần. */
    private final Map<String, Message> results = new ConcurrentHashMap<>();
    private volatile Listener listener = (kind, before, after) -> { };

    public void setListener(Listener listener) { this.listener = listener; }

    // ---- Đọc ----

    public User user(String name) { return users.get(name); }
    public Auction auction(String id) { return auctions.get(id); }
    public long stateChangedAt(String id) { return stateChangedAt.getOrDefault(id, 0L); }
    public long openCount(String seller) {
        return auctions.values().stream().filter(a -> a.seller().equals(seller) && a.state() == Auction.State.RUNNING).count();
    }
    public Collection<Auction> auctions() { return auctions.values(); }
    public synchronized Message resultOf(String user, String op) { return op.isEmpty() ? null : results.get(user + ":" + op); }

    /** Các lượt đặt giá mới nhất, mới trước cũ sau. */
    public List<Bid> bids(String auctionId, int limit) {
        List<Bid> all = bids.getOrDefault(auctionId, List.of());
        synchronized (all) {
            List<Bid> latest = new ArrayList<>(all.subList(Math.max(0, all.size() - limit), all.size()));
            Collections.reverse(latest);
            return latest;
        }
    }

    public Set<String> bidders(String auctionId) {
        List<Bid> all = bids.getOrDefault(auctionId, List.of());
        Set<String> names = new HashSet<>();
        synchronized (all) { all.forEach(b -> names.add(b.user())); }
        return names;
    }

    // ---- Luật đấu giá ----

    /** @return null nếu hợp lệ, ngược lại là gói lỗi giải thích lý do */
    public Message checkBid(String auctionId, String user, long amount, long time) {
        Auction a = auctions.get(auctionId);
        if (a == null) return Message.error("NOT_FOUND", "Không tìm thấy phiên đấu giá");
        if (a.state() == Auction.State.CANCELLED) return Message.error("CLOSED", "Phiên đã bị hủy");
        if (a.state() == Auction.State.ENDED || time >= a.endAt()) return Message.error("CLOSED", "Phiên đã kết thúc");
        if (time < a.startAt()) return Message.error("NOT_STARTED", "Phiên chưa bắt đầu");
        if (a.seller().equals(user)) return Message.error("OWN_AUCTION", "Bạn không thể đặt giá cho phiên của chính mình");
        if (user.equals(a.leader())) return Message.error("ALREADY_LEADING", "Bạn đang là người trả giá cao nhất");
        if (amount < a.minimumBid()) return Message.error("TOO_LOW", String.format("Giá phải từ %,d đ trở lên", a.minimumBid())).put("minBid", a.minimumBid());
        if (amount > AuctionService.MAX_MONEY) return Message.error("TOO_HIGH", "Giá vượt quá mức cho phép");
        return null;
    }

    /** Gọi tuần tự bởi một luồng, theo đúng thứ tự nhật ký. */
    public synchronized Message apply(LogEntry e) {
        String op = e.get("op"), actor = e.get("user");
        Message previous = resultOf(actor, op);
        if (previous != null) return previous;
        Message result = switch (e.type()) {
            case "USER" -> applyUser(e);
            case "CREATE" -> applyCreate(e);
            case "BID" -> applyBid(e);
            case "CLOSE" -> applyClose(e);
            case "CANCEL" -> applyCancel(e);
            case "EXTEND" -> applyExtend(e);
            default -> throw new IllegalStateException("Nhật ký có loại lệnh lạ: " + e.type());
        };
        if (!op.isEmpty()) results.put(actor + ":" + op, result);
        return result;
    }

    private Message applyUser(LogEntry e) {
        User u = new User(e.get("name"), e.get("salt"), e.get("hash"), e.get("role"));
        return users.putIfAbsent(u.name(), u) == null ? new Message("OK") : Message.error("NAME_TAKEN", "Tên đăng nhập đã có người dùng");
    }

    private Message applyCreate(LogEntry e) {
        long start = e.ts() + e.num("delayMs");
        Auction a = new Auction("P" + e.index(), e.get("name"), e.get("desc"), e.get("user"), e.num("startPrice"), e.num("step"),
                start, start + e.num("durationMs"), e.num("extendMs"), e.num("startPrice"), "", 0, Auction.State.RUNNING, e.index(), e.get("category"));
        bids.put(a.id(), new ArrayList<>());
        change("NEW", null, a);
        return Message.of("OK", "auction", a.id());
    }

    private Message applyBid(LogEntry e) {
        String user = e.get("user");
        long amount = e.num("amount");
        // Kiểm tra lại ở đây mới là quyết định cuối cùng: hai lượt trùng giá thì lượt đứng trước trong nhật ký thắng.
        Message problem = checkBid(e.get("auction"), user, amount, e.ts());
        if (problem != null) return problem;
        Auction a = auctions.get(e.get("auction"));
        // Chống "bắn tỉa": đặt giá trong những giây cuối thì phiên được kéo dài.
        long endAt = a.endAt() - e.ts() <= a.extendMs() ? a.endAt() + a.extendMs() : a.endAt();
        List<Bid> history = bids.get(a.id());
        synchronized (history) { history.add(new Bid(user, amount, e.ts(), e.index())); }
        change("BID", a, a.withBid(user, amount, endAt, e.index()));
        return Message.of("OK", "auction", a.id(), "amount", amount, "index", e.index(), "extended", endAt > a.endAt() ? 1 : 0);
    }

    private Message applyClose(LogEntry e) {
        Auction a = auctions.get(e.get("auction"));
        // Có thể một lượt đặt giá vừa gia hạn phiên ngay trước lệnh này: khi đó bỏ qua.
        if (a == null || a.state() != Auction.State.RUNNING || e.ts() < a.endAt()) return Message.error("IGNORED", "Chưa đến giờ kết thúc");
        stateChangedAt.put(a.id(), e.ts());
        change("ENDED", a, a.withState(Auction.State.ENDED, e.index()));
        return new Message("OK");
    }

    private Message applyCancel(LogEntry e) {
        Message problem = checkCancel(e.get("auction"), e.get("user"), e.ts());
        if (problem != null) return problem;
        Auction a = auctions.get(e.get("auction"));
        stateChangedAt.put(a.id(), e.ts());
        change("CANCELLED", a, a.withState(Auction.State.CANCELLED, e.index()));
        return new Message("OK");
    }

    public Message checkCancel(String id, String user, long time) {
        Auction a = auctions.get(id);
        User u = users.get(user);
        if (a == null) return Message.error("NOT_FOUND", "Không tìm thấy phiên đấu giá");
        boolean admin = u != null && u.role().equals("ADMIN");
        if (!admin && !a.seller().equals(user)) return Message.error("FORBIDDEN", "Chỉ người bán hoặc quản trị viên được hủy phiên");
        if (a.state() != Auction.State.RUNNING || time >= a.endAt()) return Message.error("CLOSED", "Phiên đã kết thúc");
        if (!admin && a.bidCount() > 0) return Message.error("HAS_BIDS", "Phiên đã có người đặt giá nên không thể hủy");
        return null;
    }

    private Message applyExtend(LogEntry e) {
        Auction a = auctions.get(e.get("auction"));
        long endAt = e.ts() + e.num("ms");
        if (a == null || a.state() != Auction.State.RUNNING || a.endAt() >= endAt) return Message.error("IGNORED", "Không cần gia hạn");
        change("EXTENDED", a, a.withEndAt(endAt, e.index()));
        return new Message("OK");
    }

    private void change(String kind, Auction before, Auction after) {
        auctions.put(after.id(), after);
        try { listener.onChange(kind, before, after); }
        catch (RuntimeException e) {
            // Trạng thái đã đổi thành công; lỗi hiển thị không được làm hỏng việc áp dụng nhật ký.
            System.err.printf("Không gửi được thông báo %s của phiên %s (%s)%n", kind, after.id(), e.getClass().getSimpleName());
        }
    }
}
