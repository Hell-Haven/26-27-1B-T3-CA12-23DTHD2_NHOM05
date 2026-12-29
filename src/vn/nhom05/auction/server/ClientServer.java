package vn.nhom05.auction.server;

import vn.nhom05.auction.auction.*;
import vn.nhom05.auction.cluster.ReplicaNode;
import vn.nhom05.auction.common.*;
import javax.net.ssl.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Cổng dành cho client: xác thực, nhận lệnh và đẩy cập nhật theo thời gian thực. */
public final class ClientServer implements Closeable {
    private static final int MAX_CLIENTS = 2000;
    private static final long LOGIN_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(5);
    private static final int IDLE_TIMEOUT_MS = 20_000; // client gửi PING mỗi 5 giây; im lặng lâu hơn nghĩa là đã mất mạng
    private static final int MAX_LOGIN_FAILURES = 5;
    private static final long LOGIN_LOCK_MS = 30_000;
    private static final String DUMMY_SALT = Passwords.newSalt(), DUMMY_HASH = "00".repeat(32);

    private record Failures(int failed, int hashing, long until) { }

    private final Config.Node self;
    private final ReplicaNode node;
    private final AuctionBook book;
    private final AuctionService service;
    private final PriceMulticast multicast; // null nếu máy không hỗ trợ
    private final SSLServerSocket listener;
    private final int maxConnectionsPerIp;
    private final Object accountLock = new Object();
    private final Set<ClientSession> sessions = ConcurrentHashMap.newKeySet();
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();
    private final ExecutorService threads = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "client"); t.setDaemon(true); return t; });
    private final ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "login-expiry"); t.setDaemon(true); return t; });
    private final long startedAt = System.currentTimeMillis();
    private volatile boolean closed;

    public ClientServer(Config.Node self, Tls tls, ReplicaNode node, AuctionBook book, AuctionService service, PriceMulticast multicast, Config config) throws IOException {
        this.self = self; this.node = node; this.book = book; this.service = service; this.multicast = multicast;
        maxConnectionsPerIp = Math.max(1, config.getInt("maxConnectionsPerIp", 500));
        listener = tls.listen(self.clientAddress(), false);
        book.setListener(this::onChange);
    }

    public void start() {
        expiry.scheduleWithFixedDelay(() -> expireUnauthenticated(System.currentTimeMillis()), 1, 1, TimeUnit.SECONDS);
        threads.execute(() -> {
            while (!closed) {
                try {
                    SSLSocket s = (SSLSocket) listener.accept();
                    s.setSoLinger(true, 0);
                    ClientSession session = new ClientSession(s, sessions::remove);
                    long sameIp = sessions.stream().filter(c -> c.address.equals(session.address)).count();
                    if (sessions.size() >= MAX_CLIENTS || sameIp >= maxConnectionsPerIp) session.close();
                    else { sessions.add(session); threads.execute(() -> serve(session)); }
                } catch (IOException e) { if (!closed) try { Thread.sleep(100); } catch (InterruptedException x) { return; } }
            }
        });
    }

    private void expireUnauthenticated(long now) {
        sessions.forEach(s -> { if (s.user == null && now - s.connectedAt >= LOGIN_TIMEOUT_MS) s.close(); });
    }

    private void serve(ClientSession session) {
        SSLSocket socket = session.socket;
        try {
            if (closed) return;
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(IDLE_TIMEOUT_MS);
            socket.startHandshake();
            threads.execute(session::writeLoop);
            session.send(clusterMessage());
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            while (!closed) {
                Message request = Message.read(in, Message.MAX_FROM_CLIENT);
                Message reply;
                try { reply = handle(session, request); }
                catch (IllegalArgumentException e) { reply = Message.error("BAD_REQUEST", e.getMessage()); }
                // Sao chép trước khi gắn mã gói: kết quả của lệnh ghi được nhiều nơi dùng chung.
                Message out = new Message(reply.type);
                out.fields.putAll(reply.fields);
                out.rows.addAll(reply.rows);
                String rid = request.get("rid");
                session.send(out.put("rid", rid.length() <= 64 ? rid : ""));
            }
        } catch (IOException ignored) { /* client thoát hoặc mất mạng */ }
        finally { session.close(); }
    }

    private Message handle(ClientSession s, Message m) {
        if (m.get("rid").length() > 64 || m.get("op").length() > 64)
            return Message.error("BAD_REQUEST", "rid và op tối đa 64 ký tự");
        if (Set.of("REGISTER", "BID", "CREATE", "CANCEL").contains(m.type) && m.get("op").isEmpty())
            return Message.error("BAD_REQUEST", "Lệnh ghi cần mã op");
        switch (m.type) {
            case "PING": return new Message("PONG");
            case "REGISTER": return register(m);
            case "LOGIN": return login(s, m);
            default: if (s.user == null) return Message.error("LOGIN_REQUIRED", "Bạn cần đăng nhập");
        }
        return switch (m.type) {
            case "LIST" -> list();
            case "WATCH" -> watch(s, m.get("auction"));
            case "UNWATCH" -> { s.watching.remove(m.get("auction")); yield new Message("OK"); }
            case "HISTORY" -> history(m.get("auction"), 5000);
            case "BID", "CREATE", "CANCEL" -> service.handle(s.user, m);
            case "STATUS" -> s.role.equals("ADMIN") ? status() : Message.error("FORBIDDEN", "Chỉ quản trị viên được xem");
            default -> Message.error("BAD_REQUEST", "Không hiểu lệnh " + m.type);
        };
    }

    // ---- Tài khoản ----

    private Message register(Message m) {
        Message done = book.resultOf("", m.get("op"));
        if (done != null) return done;
        String name = m.get("user"), password = m.get("password");
        if (!name.matches("[a-z0-9_]{2,20}") || name.equals("admin")) return Message.error("BAD_NAME", "Tên đăng nhập gồm 2–20 ký tự: chữ thường không dấu, số hoặc _");
        if (password.length() < 8 || password.length() > 100) return Message.error("BAD_PASSWORD", "Mật khẩu cần từ 8 đến 100 ký tự");
        if (book.user(name) != null) {
            done = book.resultOf("", m.get("op"));
            return done != null ? done : Message.error("NAME_TAKEN", "Tên đăng nhập đã có người dùng");
        }
        String salt = Passwords.newSalt();
        // Chỉ muối và mã băm đi vào nhật ký, mật khẩu thì không.
        return service.handle("", Message.of("USER", "name", name, "salt", salt, "hash", Passwords.hash(password, salt), "op", m.get("op")));
    }

    private Message login(ClientSession s, Message m) {
        String name = m.get("user"), password = m.get("password"), key = s.address + "|" + name;
        boolean synced = false;
        if (!node.hasCaughtUp()) {
            if (!node.awaitCaughtUp(2000)) return Message.error("RETRY", "Server đang khôi phục dữ liệu");
            synced = true;
        }
        AuctionBook.User u = book.user(name);
        if (u == null && !node.isPrimary() && !synced) {
            if (!node.awaitCaughtUp(2000)) return Message.error("RETRY", "Chưa đồng bộ được tài khoản");
            u = book.user(name);
        }
        if (password.length() > 100) return Message.error("BAD_LOGIN", "Sai tên đăng nhập hoặc mật khẩu");
        long now = System.currentTimeMillis();
        failures.values().removeIf(f -> f.until < now && f.hashing == 0);
        boolean[] reserved = {false};
        Failures f = failures.compute(key, (k, old) -> {
            if (old == null) old = new Failures(0, 0, now + LOGIN_LOCK_MS);
            else if (old.until < now) old = new Failures(0, old.hashing, now + LOGIN_LOCK_MS);
            if (old.failed + old.hashing >= MAX_LOGIN_FAILURES) return old;
            reserved[0] = true;
            return new Failures(old.failed, old.hashing + 1, old.until);
        });
        if (!reserved[0]) return f.failed >= MAX_LOGIN_FAILURES
                ? Message.error("LOCKED", "Sai quá nhiều lần, thử lại sau " + ((f.until - now) / 1000 + 1) + " giây")
                : Message.error("RETRY", "Đang kiểm tra các lần đăng nhập khác, hãy thử lại");
        // Vẫn tính băm khi tên không tồn tại, để không lộ tên nào có thật qua thời gian trả lời.
        boolean ok = false;
        try { ok = Passwords.matches(password, u == null ? DUMMY_SALT : u.salt(), u == null ? DUMMY_HASH : u.hash()) && u != null; }
        finally { finishLogin(key, ok); }
        if (!ok) {
            return Message.error("BAD_LOGIN", "Sai tên đăng nhập hoặc mật khẩu");
        }
        synchronized (accountLock) {
            s.user = u.name();
            s.role = u.role();
            // Giữ mười kết nối mới nhất, kể cả khi các lần đăng nhập hoàn tất khác thứ tự.
            sessions.stream().filter(c -> s.user.equals(c.user))
                    .sorted(Comparator.comparingLong((ClientSession c) -> c.connectionOrder).reversed())
                    .skip(10).toList().forEach(ClientSession::close);
        }
        replayResults(s);
        return Message.of("OK", "user", u.name(), "role", u.role());
    }

    private void finishLogin(String key, boolean correct) {
        failures.computeIfPresent(key, (k, current) -> {
            int hashing = current.hashing - 1, failed = correct ? 0 : current.failed + 1;
            // Một lần đúng xóa số sai nhưng vẫn giữ chỗ cho những lần băm chưa xong.
            return hashing == 0 && failed == 0 ? null : new Failures(failed, hashing, current.until);
        });
    }

    // ---- Xem phiên ----

    private Message describe(String type, Auction a) {
        long time = node.clusterTime();
        String state = a.state() != Auction.State.RUNNING ? a.state().name() : time < a.startAt() ? "WAITING" : "RUNNING";
        // Gửi thời gian CÒN LẠI thay vì giờ kết thúc: đồng hồ máy client sai cũng không ảnh hưởng.
        return Message.of(type, "id", a.id(), "name", a.name(), "category", a.category(), "seller", a.seller(), "price", a.price(), "step", a.step(), "minBid", a.minimumBid(),
                "leader", a.leader(), "bids", a.bidCount(), "state", state, "remainMs", Math.max(0, a.endAt() - time),
                "startsInMs", Math.max(0, a.startAt() - time), "extendMs", a.extendMs(), "version", a.version());
    }

    private Message list() {
        Message m = new Message("OK");
        book.auctions().stream()
                .sorted(Comparator.comparing((Auction a) -> a.state() != Auction.State.RUNNING)
                        .thenComparing(a -> a.state() == Auction.State.RUNNING ? a.endAt() : -a.endAt()))
                .limit(300).forEach(a -> m.rows.add(describe("", a).fields));
        return m;
    }

    private Message watch(ClientSession s, String id) {
        if (id.equals("*")) { s.watching.add(id); return list(); }
        Auction a = findAuction(id);
        if (a == null) return Message.error("NOT_FOUND", "Không tìm thấy phiên đấu giá");
        s.watching.add(id); // đăng ký trước rồi mới đọc, để không lỡ cập nhật nào ở giữa
        a = book.auction(id);
        Message m = history(id, 50);
        m.fields.putAll(describe("", a).fields);
        return m.put("desc", a.description()).put("startPrice", a.startPrice());
    }

    private Message history(String id, int limit) {
        if (findAuction(id) == null) return Message.error("NOT_FOUND", "Không tìm thấy phiên đấu giá");
        Message m = new Message("OK");
        for (AuctionBook.Bid b : book.bids(id, limit))
            m.rows.add(Message.of("", "user", b.user(), "amount", b.amount(), "ts", b.ts(), "index", b.index()).fields);
        return m;
    }

    private Auction findAuction(String id) {
        Auction auction = book.auction(id);
        if (auction == null) {
            // CREATE có thể vừa được xác nhận ở server khác nhưng bản sao này chưa áp dụng kịp.
            node.awaitCaughtUp(2000);
            auction = book.auction(id);
        }
        return auction;
    }

    // ---- Đẩy cập nhật ----

    private void onChange(String kind, Auction before, Auction after) {
        if (!node.hasCaughtUp()) return;
        if (multicast != null && node.isPrimary()) multicast.send(after, node.clusterTime());
        if (sessions.isEmpty()) return;
        byte[] update = ClientSession.frame(describe("UPDATE", after).put("kind", kind));
        for (ClientSession s : sessions)
            if (s.watching.contains("*") || s.watching.contains(after.id())) s.send(update);
        if (kind.equals("BID") && !before.leader().isEmpty()) notifyUser(before.leader(), "OUTBID", after);
        if (kind.equals("ENDED"))
            for (String bidder : book.bidders(after.id())) notifyUser(bidder, bidder.equals(after.leader()) ? "WON" : "LOST", after);
    }

    private void notifyUser(String user, String type, Auction a) {
        Message m = resultMessage(type, a);
        for (ClientSession s : sessions) if (user.equals(s.user)) s.send(m);
    }

    private Message resultMessage(String type, Auction a) {
        return Message.of(type, "id", a.id(), "name", a.name(), "price", a.price(), "winner", a.leader(), "version", a.version());
    }

    private void replayResults(ClientSession s) {
        long since = node.clusterTime() - TimeUnit.HOURS.toMillis(24);
        for (Auction a : book.auctions())
            if (a.state() == Auction.State.ENDED && book.stateChangedAt(a.id()) >= since && book.bidders(a.id()).contains(s.user))
                s.send(resultMessage(s.user.equals(a.leader()) ? "WON" : "LOST", a));
    }

    private Message clusterMessage() {
        ReplicaNode.Status st = node.status();
        return Message.of("CLUSTER", "server", self.id(), "primary", st.primary(), "role", st.role());
    }

    /** Báo cho client biết Server chủ vừa thay đổi. */
    public void announceCluster() {
        Message m = clusterMessage();
        sessions.forEach(s -> s.send(m));
    }

    /** Phát lại giá các phiên đang chạy: bù cho gói UDP bị mất và cho bảng giá vừa bật. */
    public void rebroadcast() {
        if (multicast == null || !node.isPrimary()) return;
        long time = node.clusterTime();
        for (Auction a : book.auctions()) if (a.state() == Auction.State.RUNNING || time - book.stateChangedAt(a.id()) < 60_000) multicast.send(a, time);
    }

    // ---- Giám sát ----

    private Message status() {
        ReplicaNode.Status st = node.status();
        Message m = Message.of("OK", "server", st.id(), "role", st.role(), "term", st.term(), "primary", st.primary(),
                "lastIndex", st.lastIndex(), "commitIndex", st.commitIndex(), "voter", st.voter(),
                "clients", sessions.size(), "uptimeMs", System.currentTimeMillis() - startedAt,
                "auctions", book.auctions().stream().filter(a -> a.state() == Auction.State.RUNNING).count());
        for (ReplicaNode.PeerStatus p : st.peers())
            m.rows.add(Message.of("", "id", p.id(), "online", p.online(), "lag", p.lag(), "latencyMs", String.format(Locale.ROOT, "%.1f", p.latencyMs())).fields);
        return m;
    }

    @Override public void close() {
        closed = true;
        try { listener.close(); } catch (IOException ignored) { }
        sessions.forEach(ClientSession::close);
        expiry.shutdownNow();
        threads.shutdownNow();
    }
}
