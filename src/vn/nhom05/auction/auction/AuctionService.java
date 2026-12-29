package vn.nhom05.auction.auction;

import vn.nhom05.auction.cluster.ReplicaNode;
import vn.nhom05.auction.cluster.ReplicaNode.RetryException;
import vn.nhom05.auction.common.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Xử lý lệnh ghi. Server phụ chuyển lệnh sang Server chủ; Server chủ kiểm tra, ghi nhật ký rồi mới trả lời.
 * Đồng hồ kết thúc phiên cũng chạy ở đây, chỉ trên Server chủ.
 */
public final class AuctionService implements AutoCloseable {
    public static final long MAX_MONEY = 1_000_000_000_000L;
    private static final long COMMIT_TIMEOUT_MS = 5000;
    /** Phiên sắp hết giờ lúc Server chủ gặp sự cố được cộng thêm chừng này để người mua kịp kết nối lại. */
    private static final long FAILOVER_GRACE_MS = 15_000;

    private final ReplicaNode node;
    private final AuctionBook book;
    private final Config config;
    private final long extendMs;
    /** Mỗi phiên một khóa: hai phiên khác nhau được xử lý song song. */
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final ReentrantLock creating = new ReentrantLock(true);
    private volatile long clockReadyTerm = -1;
    private final Set<String> closing = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(AuctionService::daemon);
    private final ExecutorService closers = Executors.newCachedThreadPool(AuctionService::daemon);

    public AuctionService(ReplicaNode node, AuctionBook book, Config config) {
        this.node = node;
        this.book = book;
        this.config = config;
        this.extendMs = config.getInt("extendSeconds", 30) * 1000L;
    }

    public void start() { clock.scheduleWithFixedDelay(this::closeExpired, 100, 100, TimeUnit.MILLISECONDS); }

    /**
     * @param actor tên người dùng ĐÃ đăng nhập trên kết nối này; không lấy từ gói tin của client
     */
    public Message handle(String actor, Message request) {
        try {
            if (node.isPrimary()) return execute(actor, request);
            Message forward = Message.of("FORWARD", "actor", actor, "command", request.type);
            request.fields.forEach((k, v) -> { if (!forward.fields.containsKey(k)) forward.put(k, v); });
            Message reply = node.forward(forward, (int) COMMIT_TIMEOUT_MS + 1000);
            // OK đã là xác nhận bền vững, không được đổi thành RETRY chỉ vì bản sao đọc còn chậm.
            if (reply.type.equals("OK")) node.awaitCaughtUp(2000);
            return reply;
        } catch (RetryException e) { return Message.error("RETRY", e.getMessage()); }
        catch (IllegalArgumentException e) { return Message.error("BAD_REQUEST", e.getMessage()); }
    }

    /** Lệnh do Server phụ chuyển tới (kênh nội bộ đã xác thực hai chiều). */
    public Message handleForwarded(Message forward) {
        Message request = new Message(forward.get("command"));
        request.fields.putAll(forward.fields);
        try { return execute(forward.get("actor"), request); }
        catch (RetryException e) { return Message.error("RETRY", e.getMessage()); }
        catch (IllegalArgumentException e) { return Message.error("BAD_REQUEST", e.getMessage()); }
    }

    private Message execute(String actor, Message m) throws RetryException {
        if (!node.isPrimary()) throw new RetryException("Server chủ chưa sẵn sàng");
        long term = node.status().term();
        if (m.get("op").isEmpty() || m.get("op").length() > 64)
            return Message.error("BAD_REQUEST", "Mã lệnh op cần từ 1 đến 64 ký tự");
        Message done = book.resultOf(actor, m.get("op"));
        if (done != null) return afterGrace(m, done, term); // gửi lại kết quả đã xử lý
        Message result = switch (m.type) {
            case "BID" -> bid(actor, m);
            case "CREATE" -> create(actor, m);
            case "CANCEL" -> cancel(actor, m);
            case "USER" -> commit("USER", fields("name", m.get("name"), "salt", m.get("salt"), "hash", m.get("hash"), "role", "USER", "op", m.get("op")));
            default -> Message.error("BAD_REQUEST", "Không hiểu lệnh " + m.type);
        };
        if (result.isError()) {
            done = book.resultOf(actor, m.get("op"));
            if (done != null) result = done;
            synchronized (node) {
                if (!node.isPrimary() || node.status().term() != term)
                    throw new RetryException("Đã đổi Server chủ");
            }
        }
        return afterGrace(m, result, term);
    }

    private Message afterGrace(Message request, Message result, long term) throws RetryException {
        if (result.get("code").equals("CLOSED") && clockReadyTerm != term) {
            Auction a = book.auction(request.get("auction"));
            if (a != null && a.state() == Auction.State.RUNNING)
                throw new RetryException("Đang bù giờ sau khi đổi Server chủ");
        }
        return result;
    }

    private Message cancel(String actor, Message m) throws RetryException {
        String id = m.get("auction");
        Message problem = book.checkCancel(id, actor, node.clusterTime());
        if (problem != null) return problem;
        return underLock(id, () -> {
            Message current = book.checkCancel(id, actor, node.clusterTime());
            return current != null ? current : commit("CANCEL", fields("auction", id, "user", actor, "op", m.get("op")));
        });
    }

    private Message bid(String actor, Message m) throws RetryException {
        String id = m.get("auction");
        long amount = m.num("amount");
        if (book.auction(id) == null) return Message.error("NOT_FOUND", "Không tìm thấy phiên đấu giá");
        return underLock(id, () -> {
            Message done = book.resultOf(actor, m.get("op"));
            if (done != null) return done;
            // Giữ khóa tới khi lượt này được xác nhận, nên lượt sau luôn được so với giá mới nhất.
            Message problem = book.checkBid(id, actor, amount, node.clusterTime());
            return problem != null ? problem : commit("BID", fields("auction", id, "user", actor, "amount", amount, "op", m.get("op")));
        });
    }

    private Message create(String actor, Message m) throws RetryException {
        // Giữ việc đếm và ghi CREATE liền nhau; hạn mức chỉ kiểm tra trước ghi, không đổi luật phát lại.
        creating.lock();
        try { return createChecked(actor, m); }
        finally { creating.unlock(); }
    }

    private Message createChecked(String actor, Message m) throws RetryException {
        String category = m.get("category");
        if (category.isEmpty()) category = Auction.DEFAULT_CATEGORY;
        if (!Auction.CATEGORIES.contains(category)) throw new IllegalArgumentException("Danh mục không hợp lệ");
        if (book.openCount(actor) >= AuctionBook.MAX_OPEN_PER_SELLER)
            return Message.error("LIMIT", "Mỗi người bán chỉ được mở tối đa 20 phiên");
        String name = m.get("name").strip(), desc = m.get("desc").strip();
        long price = m.num("startPrice"), step = m.num("step"), duration = m.num("durationSec"), delay = m.num("delaySec");
        if (name.isEmpty() || name.length() > 100) throw new IllegalArgumentException("Tên sản phẩm cần từ 1 đến 100 ký tự");
        if (desc.length() > 1000) throw new IllegalArgumentException("Mô tả tối đa 1000 ký tự");
        if (price < 1 || price > MAX_MONEY) throw new IllegalArgumentException("Giá khởi điểm không hợp lệ");
        if (step < 1 || step > MAX_MONEY) throw new IllegalArgumentException("Bước giá không hợp lệ");
        if (duration < 5 || duration > 30 * 86400) throw new IllegalArgumentException("Thời lượng cần từ 5 giây đến 30 ngày");
        if (delay < 0 || delay > 30 * 86400) throw new IllegalArgumentException("Thời gian chờ bắt đầu không hợp lệ");
        return commit("CREATE", fields("user", actor, "name", name, "desc", desc, "category", category, "startPrice", price, "step", step,
                "delayMs", delay * 1000, "durationMs", duration * 1000, "extendMs", extendMs, "op", m.get("op")));
    }

    private Message commit(String type, Map<String, String> fields) throws RetryException {
        return awaitCommit(node.submit(type, fields));
    }

    private Message awaitCommit(CompletableFuture<Message> result) throws RetryException {
        try { return result.get(COMMIT_TIMEOUT_MS, TimeUnit.MILLISECONDS); }
        catch (TimeoutException e) { throw new RetryException("Chưa đủ server xác nhận"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new RetryException("Server đang dừng"); }
        catch (ExecutionException e) {
            if (e.getCause() instanceof RetryException r) throw r;
            throw new IllegalStateException(e.getCause());
        }
    }

    private interface Action { Message run() throws RetryException; }

    private Message underLock(String auctionId, Action action) throws RetryException {
        ReentrantLock lock = locks.computeIfAbsent(auctionId, k -> new ReentrantLock(true)); // công bằng: ai đến trước xử lý trước
        lock.lock();
        try { return action.run(); } finally { lock.unlock(); }
    }

    // ---- Đồng hồ phiên ----

    private void closeExpired() {
        long term = node.status().term();
        if (!node.isPrimary() || clockReadyTerm != term) return;
        long time = node.clusterTime();
        for (Auction a : book.auctions()) {
            if (a.state() != Auction.State.RUNNING || time < a.endAt() || !closing.add(a.id())) continue;
            closers.execute(() -> {
                try { underLock(a.id(), () -> {
                    CompletableFuture<Message> result;
                    // Kiểm tra nhiệm kỳ và xếp CLOSE phải liền nhau, tránh đổi chủ ngay giữa hai bước.
                    synchronized (node) {
                        if (!node.isPrimary() || node.status().term() != term || clockReadyTerm != term)
                            return Message.error("RETRY", "Nhiệm kỳ đã thay đổi");
                        result = node.submit("CLOSE", fields("auction", a.id()));
                    }
                    return awaitCommit(result);
                }); }
                catch (RetryException e) { /* lần quét sau, hoặc Server chủ mới, sẽ làm lại */ }
                finally { closing.remove(a.id()); }
            });
        }
    }

    /** Vừa trở thành Server chủ và đã có đủ dữ liệu. */
    public void onBecamePrimary() {
        long term = node.status().term();
        try {
            long time = node.clusterTime();
            for (Auction a : book.auctions())
                if (a.state() == Auction.State.RUNNING && a.endAt() < time + FAILOVER_GRACE_MS)
                    commit("EXTEND", fields("auction", a.id(), "ms", FAILOVER_GRACE_MS, "reason", "Đổi Server chủ"));
            seed();
        } catch (RetryException e) { /* lại mất quyền Server chủ; server kế tiếp sẽ làm */ }
        finally {
            // Mở đồng hồ cả khi bù giờ lỗi để phiên không bị kẹt mãi.
            // Callback nhiệm kỳ cũ hoàn tất muộn không được ghi đè nhiệm kỳ mới đã sẵn sàng.
            synchronized (this) { clockReadyTerm = Math.max(clockReadyTerm, term); }
        }
    }

    private void seed() throws RetryException {
        String adminPassword = config.get("admin.password", "");
        if (book.user("admin") == null && !adminPassword.isEmpty()) addUser("admin", adminPassword, "ADMIN");
        if (!config.get("demo", "false").equals("true") || !book.auctions().isEmpty()) return;
        for (String name : List.of("an", "binh", "chi")) if (book.user(name) == null) addUser(name, "demo1234", "USER");
        Object[][] samples = {
                {"Máy ảnh Canon AE-1 Program", "Máy phim 35mm, ống kính 50mm f/1.8, đo sáng hoạt động tốt.", 2_500_000, 100_000, 1800, "Đồ công nghệ"},
                {"Đồng hồ Seiko 5 Automatic", "Đời 1985, dây thép nguyên bản, đã lau dầu.", 1_200_000, 50_000, 3600, "Đồng hồ & Trang sức"},
                {"Đàn guitar Yamaha FG-180", "Nhãn đỏ, mặt gỗ vân sam, có vài vết xước nhỏ.", 3_000_000, 200_000, 7200, "Nghệ thuật & Sưu tầm"}};
        for (Object[] s : samples)
            create("chi", Message.of("CREATE", "name", s[0], "desc", s[1], "category", s[5], "startPrice", s[2], "step", s[3], "durationSec", s[4], "delaySec", 0));
    }

    private void addUser(String name, String password, String role) throws RetryException {
        String salt = Passwords.newSalt();
        commit("USER", fields("name", name, "salt", salt, "hash", Passwords.hash(password, salt), "role", role));
    }

    private static Map<String, String> fields(Object... pairs) { return Message.of("", pairs).fields; }
    private static Thread daemon(Runnable r) { Thread t = new Thread(r, "auction"); t.setDaemon(true); return t; }

    @Override public void close() { clock.shutdownNow(); closers.shutdownNow(); }
}
