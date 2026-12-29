package vn.nhom05.auction;

import vn.nhom05.auction.auction.*;
import vn.nhom05.auction.cluster.*;
import vn.nhom05.auction.common.*;
import vn.nhom05.auction.server.*;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static vn.nhom05.auction.TestKit.*;

/** Mọi lệnh đều qua TLS/socket thật, ba server chạy trong cùng tiến trình. */
public final class AuctionServerTest {
    private static final String PASSWORD = "test-user-123";
    private static final List<Client> opened = Collections.synchronizedList(new ArrayList<>());
    private static final class Client implements AutoCloseable {
        final SSLSocket socket;
        final java.util.concurrent.locks.ReentrantLock requestLock = new java.util.concurrent.locks.ReentrantLock();
        final BlockingQueue<Message> replies = new LinkedBlockingQueue<>(), pushes = new LinkedBlockingQueue<>();
        final Queue<Message> observed = new ConcurrentLinkedQueue<>();
        Client(TestKit.Fixture f, int id) throws Exception {
            socket = f.clientTls().connect(f.config().nodes.get(id).clientAddress(), 10000);
            socket.setSoTimeout(0);
            Thread.ofVirtual().start(() -> {
                try {
                    DataInputStream in = new DataInputStream(socket.getInputStream());
                    while (!socket.isClosed()) {
                        Message m = Message.read(in, Message.MAX);
                        if (m.get("rid").isEmpty()) { observed.add(m); pushes.add(m); }
                        else replies.add(m);
                    }
                } catch (IOException ignored) { }
            });
            Thread.ofVirtual().start(() -> {
                try {
                    while (!socket.isClosed()) {
                        Thread.sleep(5000);
                        if (!socket.isClosed()) request(new Message("PING"));
                    }
                } catch (Exception ignored) { }
            });
        }
        Message request(Message m) throws Exception {
            // synchronized giữ chặt carrier của virtual thread trên JDK 21 khi đang chờ socket.
            requestLock.lock();
            try {
                m.put("rid", UUID.randomUUID()); m.write(socket.getOutputStream());
                Message reply = replies.poll(12, TimeUnit.SECONDS);
                check(reply != null, "Server phải trả lời " + m.type);
                equal(m.get("rid"), reply.get("rid"), "Mã gói trả lời"); return reply;
            } finally { requestLock.unlock(); }
        }
        Message push(String type, String id) throws Exception {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < until) {
                Message m = pushes.poll(100, TimeUnit.MILLISECONDS);
                if (m != null && m.type.equals(type) && m.get("id").equals(id)) return m;
            }
            throw new AssertionError("Thiếu thông báo " + type + " của " + id);
        }
        public void close() throws IOException { socket.close(); }
    }
    private static Client connect(TestKit.Fixture f, int id) throws Exception {
        Client c = new Client(f, id); opened.add(c); return c;
    }
    private static Message command(String type, Object... fields) { return Message.of(type, fields).put("op", UUID.randomUUID()); }
    private static void ok(Message m) { equal("OK", m.type, "Lệnh thành công: " + m); }
    private static void login(Client c, String user) throws Exception { ok(c.request(Message.of("LOGIN", "user", user, "password", PASSWORD))); }
    private static String create(Client c, int seconds) throws Exception {
        Message m = c.request(command("CREATE", "name", "Sản phẩm kiểm thử", "desc", "Mô tả", "startPrice", 100,
                "step", 10, "durationSec", seconds, "delaySec", 0)); ok(m); return m.get("auction");
    }
    private static void multicast(TestKit.Fixture f, String host) throws Exception {
        Config config = Config.of(f.dir(), List.of(new Config.Node(1, host, 7231, 7331)), Map.of("multicast", "230.5.5.5:7231"));
        try (MulticastSocket receiver = PriceMulticast.join(config);
             PriceMulticast sender = new PriceMulticast(config, config.nodes.get(1), f.serverTls())) {
            receiver.setSoTimeout(4000);
            Auction a = new Auction("udp", "Giá multicast", "", "seller", 100, 10, 0, Long.MAX_VALUE, 0, 100, "an", 1, Auction.State.RUNNING, 9);
            sender.send(a, System.currentTimeMillis());
            byte[] data = new byte[8192]; DatagramPacket packet = new DatagramPacket(data, data.length); receiver.receive(packet);
            Message m = PriceMulticast.open(data, packet.getLength(), f.clientTls().certificate.getPublicKey());
            check(m != null, "Nhận và xác minh multicast qua " + host); equal("udp", m.get("id"), "Đúng gói multicast");
            data[packet.getLength() - 2] ^= 1;
            check(PriceMulticast.open(data, packet.getLength(), f.clientTls().certificate.getPublicKey()) == null, "Loại gói bị sửa");
            check(PriceMulticast.open(new byte[300], 300, f.clientTls().certificate.getPublicKey()) == null, "Loại gói giả");
        }
    }
    private static Object field(Object target, String name) throws Exception {
        var f = target.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(target);
    }
    private static long clockGate(AuctionServer server) throws Exception {
        var f = AuctionService.class.getDeclaredField("clockReadyTerm"); f.setAccessible(true);
        return f.getLong(field(server, "service"));
    }
    private static void seedUsers(AuctionServer primary, String prefix, int count) throws Exception {
        // Tài khoản tải được chuẩn bị qua nhật ký; REGISTER thật có ca riêng lặp 50 lần.
        String salt = Passwords.newSalt(), hash = Passwords.hash(PASSWORD, salt);
        List<CompletableFuture<Message>> users = new ArrayList<>();
        for (int i = 0; i < count; i++) users.add(primary.node().submit("USER", Message.of("", "name", prefix + i,
                "salt", salt, "hash", hash, "role", "USER", "op", UUID.randomUUID()).fields));
        for (var user : users) ok(user.get(10, TimeUnit.SECONDS));
    }
    private static void crossServerAccounts(TestKit.Fixture f, int primaryId, int backupId) throws Exception {
        run("50 lần đăng ký ở phụ A, đăng nhập ngay ở phụ B", () -> {
            int other = 6 - primaryId - backupId;
            Client register = connect(f, backupId), login = connect(f, other);
            for (int i = 0; i < 50; i++) {
                String user = "cross" + i;
                ok(register.request(command("REGISTER", "user", user, "password", PASSWORD)));
                login(login, user); // Không chờ và không thử lại khi BAD_LOGIN.
            }
        });
    }
    private static void crossServerAuctions(TestKit.Fixture f, int primaryId) throws Exception {
        int first = primaryId % 3 + 1, second = 6 - primaryId - first;
        Client writer = connect(f, primaryId);
        List<Client> readers = List.of(connect(f, first), connect(f, second), connect(f, first), connect(f, second));
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            login(writer, "seller");
            for (Client reader : readers) login(reader, "seller");
            for (int i = 0; i < 50; i++) {
                String id = create(writer, 120);
                List<Future<Message>> replies = new ArrayList<>();
                for (int n = 0; n < readers.size(); n++) {
                    Client reader = readers.get(n); String type = n < 2 ? "WATCH" : "HISTORY";
                    replies.add(pool.submit(() -> reader.request(Message.of(type, "auction", id))));
                }
                for (int n = 0; n < replies.size(); n++) {
                    Message reply = replies.get(n).get(12, TimeUnit.SECONDS); ok(reply);
                    if (n < 2) equal(id, reply.get("id"), "Mở đúng phiên vừa tạo ở server khác");
                }
                ok(writer.request(command("CANCEL", "auction", id)));
            }
        } finally {
            writer.close(); for (Client reader : readers) reader.close();
        }
    }
    private static void parallelLogin(TestKit.Fixture f, AuctionServer primary, int id) throws Exception {
        seedUsers(primary, "guess", 1);
        List<Client> clients = new ArrayList<>();
        for (int i = 0; i < 40; i++) clients.add(connect(f, id));
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Message>> replies = new ArrayList<>();
            for (Client c : clients) replies.add(pool.submit(() -> { go.await(); return c.request(Message.of("LOGIN", "user", "guess0", "password", "wrong")); }));
            go.countDown(); int attempted = 0, locked = 0;
            for (var reply : replies) {
                String code = reply.get().get("code");
                if (code.equals("BAD_LOGIN")) attempted++;
                else { check(Set.of("LOCKED", "RETRY").contains(code), "Chặn trước khi băm: " + code); locked++; }
            }
            equal(5, attempted, "Chỉ băm năm lần đoán"); equal(35, locked, "Chặn các lần còn lại");
            equal("LOCKED", clients.getFirst().request(Message.of("LOGIN", "user", "guess0", "password", PASSWORD)).get("code"), "Không vượt khóa bằng song song");
        } finally { for (Client c : clients) c.close(); }
    }
    private static void limits(TestKit.Fixture f, AuctionServer primary, Client seller, Client bidder, int id) throws Exception {
        for (String type : List.of("BID", "CREATE", "CANCEL", "REGISTER"))
            equal("BAD_REQUEST", seller.request(new Message(type)).get("code"), "Bắt buộc op " + type);
        equal("BAD_REQUEST", seller.request(command("CANCEL", "auction", "missing").put("op", "x".repeat(65))).get("code"), "Giới hạn op");
        equal("NOT_FOUND", seller.request(Message.of("HISTORY", "auction", "missing")).get("code"), "Lịch sử phiên thiếu");
        Map<?, ?> locks = (Map<?, ?>) field(field(primary, "service"), "locks"); int before = locks.size();
        for (int i = 0; i < 50; i++) equal("NOT_FOUND", seller.request(command("CANCEL", "auction", "missing" + i)).get("code"), "Không ghi CANCEL giả");
        equal(before, locks.size(), "Không giữ khóa cho phiên không tồn tại");
        try (SSLSocket raw = f.clientTls().connect(f.config().nodes.get(id).clientAddress(), 5000)) {
            DataInputStream in = new DataInputStream(raw.getInputStream()); Message.read(in, Message.MAX);
            Message.of("PING", "rid", "x".repeat(65)).write(raw.getOutputStream());
            Message error = Message.read(in, Message.MAX);
            equal("BAD_REQUEST", error.get("code"), "Giới hạn rid"); check(error.get("rid").length() <= 64, "Không phản chiếu rid quá dài");
        }
        seedUsers(primary, "limit", 1); Client limit = connect(f, id); login(limit, "limit0");
        List<CompletableFuture<Message>> creates = new ArrayList<>();
        for (int i = 0; i < 19; i++) creates.add(primary.node().submit("CREATE", Message.of("", "user", "limit0", "name", "Hạn mức", "desc", "",
                "startPrice", 100, "step", 10, "delayMs", 0, "durationMs", 120000, "extendMs", 0, "op", UUID.randomUUID()).fields));
        for (var create : creates) ok(create.get(10, TimeUnit.SECONDS));
        Client other = connect(f, id); login(other, "limit0");
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch start = new CountDownLatch(1); List<Future<Message>> replies = new ArrayList<>();
            for (Client c : List.of(limit, other)) replies.add(pool.submit(() -> {
                start.await();
                return c.request(command("CREATE", "name", "Cùng tạo", "desc", "", "startPrice", 100, "step", 10, "durationSec", 120, "delaySec", 0));
            }));
            start.countDown(); List<Message> results = List.of(replies.get(0).get(), replies.get(1).get());
            equal(1L, results.stream().filter(m -> m.type.equals("OK")).count(), "Service chỉ cho thêm một phiên khi đang có 19");
            equal(1L, results.stream().filter(m -> m.get("code").equals("LIMIT")).count(), "Lượt đồng thời còn lại bị chặn trước khi ghi");
        } finally { other.close(); }
        equal("LIMIT", limit.request(command("CREATE", "name", "Vượt mức", "desc", "", "startPrice", 100, "step", 10, "durationSec", 120, "delaySec", 0)).get("code"), "Tối đa 20 phiên");
        limit.close();
        slowReader(f, primary, seller, bidder, id);
        queueBudget(f, primary, id);
    }

    private static void queueBudget(TestKit.Fixture f, AuctionServer primary, int id) throws Exception {
        seedUsers(primary, "budget", 1);
        try (SSLSocket raw = f.clientTls().connect(f.config().nodes.get(id).clientAddress(), 5000)) {
            raw.setReceiveBufferSize(1024); raw.setSoLinger(true, 0);
            DataInputStream in = new DataInputStream(raw.getInputStream()); Message.read(in, Message.MAX);
            Message.of("LOGIN", "user", "budget0", "password", PASSWORD, "rid", "login").write(raw.getOutputStream());
            ok(Message.read(in, Message.MAX));
            Set<?> sessions = (Set<?>) field(field(primary, "clients"), "sessions");
            Object session = sessions.stream().filter(v -> { try { return "budget0".equals(field(v, "user")); } catch (Exception e) { throw new RuntimeException(e); } }).findFirst().orElseThrow();
            ((SSLSocket) field(session, "socket")).setSendBufferSize(1024);
            var frameMethod = session.getClass().getDeclaredMethod("frame", Message.class); frameMethod.setAccessible(true);
            byte[] frame = (byte[]) frameMethod.invoke(null, Message.of("UPDATE", "padding", "x".repeat(1_100_000)));
            var send = session.getClass().getDeclaredMethod("send", byte[].class); send.setAccessible(true);
            // Ít hơn 5000 gói vẫn phải bị ngắt khi tổng byte vượt 4 MB.
            for (int i = 0; i < 8; i++) send.invoke(session, (Object) frame);
            check(!sessions.contains(session), "Ngắt theo ngân sách byte");
            check(((java.util.concurrent.atomic.AtomicLong) field(session, "pendingBytes")).get() <= 4 * 1024 * 1024, "Không giữ quá 4 MB chờ gửi");
        }
    }
    private static void slowReader(TestKit.Fixture f, AuctionServer primary, Client seller, Client bidder, int id) throws Exception {
        seedUsers(primary, "slow", 1);
        SSLSocket raw = f.clientTls().connect(f.config().nodes.get(id).clientAddress(), 5000);
        raw.setReceiveBufferSize(1024);
        DataInputStream in = new DataInputStream(raw.getInputStream()); Message.read(in, Message.MAX);
        Message.of("LOGIN", "user", "slow0", "password", PASSWORD, "rid", "login").write(raw.getOutputStream());
        ok(Message.read(in, Message.MAX));
        Message.of("WATCH", "auction", "*", "rid", "watch").write(raw.getOutputStream()); ok(Message.read(in, Message.MAX));
        Set<?> sessions = (Set<?>) field(field(primary, "clients"), "sessions");
        for (Object session : sessions) if ("slow0".equals(field(session, "user"))) ((SSLSocket) field(session, "socket")).setSendBufferSize(1024);
        Thread writer = Thread.ofVirtual().start(() -> {
            try { for (int i = 0; i < 20000; i++) Message.of("PING", "rid", "s".repeat(64)).write(raw.getOutputStream()); }
            catch (IOException expected) { }
        });
        try {
            await("gỡ client không đọc khỏi sessions", 8000, () -> sessions.stream().noneMatch(session -> {
                try { return "slow0".equals(field(session, "user")); } catch (Exception e) { throw new RuntimeException(e); }
            }));
            String auction = create(seller, 120); long start = System.nanoTime();
            ok(bidder.request(command("BID", "auction", auction, "amount", 100)));
            check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 4000, "Luồng apply không bị client chậm chặn");
        } finally {
            raw.setSoLinger(true, 0); raw.close(); writer.join(1000);
        }
    }
    private static void extension(TestKit.Fixture f, AuctionServer primary, Client seller, Client bidder) throws Exception {
        Message created = primary.node().submit("CREATE", Message.of("", "user", "seller", "name", "Gia hạn", "desc", "",
                "startPrice", 100, "step", 10, "delayMs", 0, "durationMs", 5000, "extendMs", 30000, "op", UUID.randomUUID()).fields).get(5, TimeUnit.SECONDS);
        ok(created); String id = created.get("auction");
        equal("1", bidder.request(command("BID", "auction", id, "amount", 100)).get("extended"), "Đặt sát giờ được gia hạn qua socket");
        Message state = bidder.request(Message.of("WATCH", "auction", id)); check(state.num("remainMs") > 30000, "Thêm 30 giây");
        Thread.sleep(5100);
        equal("IGNORED", primary.node().submit("CLOSE", Map.of("auction", id)).get(5, TimeUnit.SECONDS).get("code"), "CLOSE theo hạn cũ không chốt phiên");
        equal("RUNNING", bidder.request(Message.of("WATCH", "auction", id)).get("state"), "Chưa chốt sau hạn cũ");
    }
    private static void longOutage(TestKit.Fixture f, AuctionServer[] servers, Client seller, int primaryId, int backupId) throws Exception {
        run("đăng nhập lúc khôi phục, bù giờ sau gián đoạn dài và gửi lại lúc đổi chủ", () -> {
            int other = 6 - primaryId - backupId;
            Client actor = connect(f, backupId); ok(actor.request(command("REGISTER", "user", "recover", "password", PASSWORD))); login(actor, "recover");
            String stable = create(seller, 120), op = UUID.randomUUID().toString();
            Message bid = actor.request(Message.of("BID", "auction", stable, "amount", 100, "op", op)); ok(bid);
            String expired = create(seller, 5);
            for (AuctionServer server : servers) check(server.node().awaitCaughtUp(3000), "Bắt kịp trước gián đoạn");
            AuctionService oldService = (AuctionService) field(servers[primaryId - 1], "service");
            for (int number : new int[]{other, primaryId, backupId}) { servers[number - 1].close(); servers[number - 1] = null; }
            equal("RETRY", oldService.handleForwarded(Message.of("FORWARD", "command", "BID", "actor", "recover", "auction", stable, "amount", 100, "op", op)).get("code"), "Chủ cũ không trả kết luận từ sổ cũ");
            servers[backupId - 1] = new AuctionServer(backupId, f.config(), f.dir().resolve("s" + backupId));
            Client restoring = connect(f, backupId);
            for (int i = 0; i < 6; i++) equal("RETRY", restoring.request(Message.of("LOGIN", "user", "recover", "password", PASSWORD)).get("code"), "Chưa bắt kịp không tính sai mật khẩu");
            Thread.sleep(21000);
            servers[primaryId - 1] = new AuctionServer(primaryId, f.config(), f.dir().resolve("s" + primaryId));
            await("chủ mới sau gián đoạn", 15000, () -> Arrays.stream(servers).filter(Objects::nonNull).anyMatch(v -> v.node().isPrimary()));
            AuctionServer current = Arrays.stream(servers).filter(Objects::nonNull).filter(v -> v.node().isPrimary()).findFirst().orElseThrow();
            await("bù giờ nhiệm kỳ mới", 10000, () -> { try { return clockGate(current) == current.node().status().term(); } catch (Exception e) { throw new RuntimeException(e); } });
            Client observer = connect(f, current.node().id); login(observer, "seller");
            Message state = observer.request(Message.of("WATCH", "auction", expired));
            equal("RUNNING", state.get("state"), "Phiên quá giờ lâu vẫn được bù"); check(state.num("remainMs") > 10000, "Bù thành 15 giây từ lúc nhận chức");
            login(restoring, "recover");
            Message replay = restoring.request(Message.of("BID", "auction", stable, "amount", 100, "op", op)); ok(replay);
            equal(bid.get("index"), replay.get("index"), "Gửi lại sau đổi chủ không thành lỗi luật");
            check(restoring.observed.stream().noneMatch(m -> m.type.equals("OUTBID")), "Không phát lại OUTBID khi dựng sổ");
        });
    }
    private static Object sessionFor(AuctionServer server, Client client) throws Exception {
        Set<?> sessions = (Set<?>) field(field(server, "clients"), "sessions");
        return sessions.stream().filter(s -> {
            try { return ((SSLSocket) field(s, "socket")).getPort() == client.socket.getLocalPort(); }
            catch (Exception e) { throw new RuntimeException(e); }
        }).findFirst().orElseThrow();
    }
    private static void accountConnections(TestKit.Fixture f, AuctionServer primary, int id) throws Exception {
        seedUsers(primary, "account", 1);
        List<Client> clients = new ArrayList<>(); List<Object> sessions = new ArrayList<>();
        try {
            for (int i = 0; i < 11; i++) {
                Client c = connect(f, id); clients.add(c); login(c, "account0"); sessions.add(sessionFor(primary, c));
            }
            Set<?> active = (Set<?>) field(field(primary, "clients"), "sessions");
            check(!active.contains(sessions.getFirst()), "Đã gỡ kết nối cũ nhất");
            for (int i = 1; i < clients.size(); i++) {
                check(active.contains(sessions.get(i)), "Giữ mười kết nối mới nhất");
                equal("PONG", clients.get(i).request(new Message("PING")).type, "Kết nối còn hoạt động");
            }
            SSLSocket old = (SSLSocket) field(sessions.getFirst(), "socket");
            await("đóng socket cũ", 2000, old::isClosed);
        } finally { for (Client c : clients) c.close(); }
    }
    private static void loginDeadline(TestKit.Fixture f, AuctionServer primary, int id) throws Exception {
        Client anonymous = connect(f, id); Object session = sessionFor(primary, anonymous);
        Object server = field(primary, "clients");
        var expire = server.getClass().getDeclaredMethod("expireUnauthenticated", long.class); expire.setAccessible(true);
        long accepted = (long) field(session, "connectedAt");
        Set<?> active = (Set<?>) field(server, "sessions");
        expire.invoke(server, accepted + 31_000); check(active.contains(session), "Không ngắt sau 30 giây");
        expire.invoke(server, accepted + 299_999); check(active.contains(session), "Chưa đủ năm phút");
        equal("PONG", anonymous.request(new Message("PING")).type, "Vẫn chờ đăng nhập được");
        expire.invoke(server, accepted + 300_000); check(!active.contains(session), "Ngắt đúng hạn năm phút");
        anonymous.close();
    }
    private static void watchRace(TestKit.Fixture f, AuctionServer primary, Client seller, int id) throws Exception {
        seedUsers(primary, "watcher", 1); Client watcher = connect(f, id); login(watcher, "watcher0");
        String auction = create(seller, 120); Object session = sessionFor(primary, watcher);
        Set<String> delegate = ConcurrentHashMap.newKeySet();
        Set<String> injected = new AbstractSet<>() {
            boolean changed;
            public Iterator<String> iterator() { return delegate.iterator(); }
            public int size() { return delegate.size(); }
            public boolean contains(Object value) { return delegate.contains(value); }
            public boolean add(String value) {
                if (!changed && value.equals(auction)) {
                    changed = true;
                    try { ok(primary.node().submit("BID", Message.of("", "auction", auction, "user", "an", "amount", 100, "op", UUID.randomUUID()).fields).get(5, TimeUnit.SECONDS)); }
                    catch (Exception e) { throw new RuntimeException(e); }
                }
                return delegate.add(value);
            }
        };
        // Đưa BID vào đúng khe giữa lần đọc đầu và đăng ký theo dõi, không cần chạy đua ngẫu nhiên.
        var watching = session.getClass().getDeclaredField("watching"); watching.setAccessible(true); watching.set(session, injected);
        Message state = watcher.request(Message.of("WATCH", "auction", auction));
        equal("an", state.get("leader"), "Ảnh WATCH có lượt vừa áp dụng trước watching.add");
        equal("1", state.get("bids"), "Phiên và lịch sử đọc sau khi theo dõi");
        watcher.close();
    }
    private static void correctParallelLogin(TestKit.Fixture f, AuctionServer primary, int id) throws Exception {
        seedUsers(primary, "correct", 1); List<Client> clients = new ArrayList<>();
        for (int i = 0; i < 8; i++) clients.add(connect(f, id));
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Message>> replies = new ArrayList<>();
            for (Client c : clients) replies.add(pool.submit(() -> { start.await(); return c.request(Message.of("LOGIN", "user", "correct0", "password", PASSWORD)); }));
            start.countDown();
            for (int i = 0; i < replies.size(); i++) {
                Message reply = replies.get(i).get();
                check(reply.type.equals("OK") || reply.get("code").equals("RETRY"), "Đúng mật khẩu không thành LOCKED: " + reply);
            }
            for (Client c : clients) login(c, "correct0");
        } finally { for (Client c : clients) c.close(); }
    }
    private static void configuredIpLimit(TestKit.Fixture f, AuctionServer primary) throws Exception {
        equal(500, field(field(primary, "clients"), "maxConnectionsPerIp"), "Mặc định 500/IP");
        Path file = f.dir().resolve("ip-limit.properties");
        Files.writeString(file, "server.1=127.0.0.2:7231:7331\nmaxConnectionsPerIp=2\n");
        Config config = Config.load(file); AuctionBook book = new AuctionBook();
        try (AuctionService service = new AuctionService(primary.node(), book, config);
             ClientServer limited = new ClientServer(config.nodes.get(1), f.serverTls(), primary.node(), book, service, null, config)) {
            limited.start();
            try (SSLSocket one = f.clientTls().connect(config.nodes.get(1).clientAddress(), 2000);
                 SSLSocket two = f.clientTls().connect(config.nodes.get(1).clientAddress(), 2000)) {
                try (SSLSocket unexpected = f.clientTls().connect(config.nodes.get(1).clientAddress(), 2000)) {
                    throw new AssertionError("Cấu hình 2/IP phải từ chối kết nối thứ ba");
                } catch (EOFException | SocketException | javax.net.ssl.SSLException expected) { }
            }
        }
    }
    private static Message categoryCreate(String category) {
        Message m = command("CREATE", "name", "Sản phẩm phân loại", "desc", "Mô tả", "startPrice", 100,
                "step", 10, "durationSec", 300, "delaySec", 0);
        if (category != null) m.put("category", category);
        return m;
    }
    private static void categoryViews(Client[] clients, Map<String, String> expected) throws Exception {
        for (Client client : clients) {
            Message list = client.request(new Message("LIST")); ok(list);
            for (var entry : expected.entrySet()) {
                Message watch = client.request(Message.of("WATCH", "auction", entry.getKey())); ok(watch);
                equal(entry.getValue(), watch.get("category"), "Danh mục WATCH trên mỗi server");
                Map<String, String> row = list.rows.stream().filter(v -> entry.getKey().equals(v.get("id"))).findFirst().orElseThrow();
                equal(entry.getValue(), row.get("category"), "Danh mục LIST trên mỗi server");
            }
        }
    }
    private static void categoryTest() throws Exception {
        TestKit.Fixture base = fixture(tempDir("categories"), 7231, 7331);
        Config config = Config.of(base.dir(), base.config().nodes.values(), Map.of("keystore.password", base.config().get("keystore.password", ""),
                "admin.password", "test-admin-123", "demo", "true", "extendSeconds", "0", "multicast", "off"));
        TestKit.Fixture f = new TestKit.Fixture(base.dir(), base.configFile(), config, base.serverTls(), base.clientTls());
        AuctionServer[] servers = new AuctionServer[3]; Client[] clients = new Client[3];
        Map<String, String> expected = new LinkedHashMap<>();
        try {
            for (int i = 0; i < 3; i++) {
                Path data = f.dir().resolve("s" + (i + 1)); LogStore.initialize(data);
                servers[i] = new AuctionServer(i + 1, config, data);
            }
            await("chủ sẵn sàng", 20000, () -> Arrays.stream(servers).anyMatch(v -> v.node().isPrimary()));
            AuctionServer primary = Arrays.stream(servers).filter(v -> v.node().isPrimary()).findFirst().orElseThrow();
            await("tạo xong dữ liệu demo", 10000, () -> { try { return clockGate(primary) == primary.node().status().term(); } catch (Exception e) { throw new RuntimeException(e); } });
            for (int i = 0; i < 3; i++) {
                check(servers[i].node().awaitCaughtUp(5000), "Bắt kịp dữ liệu demo"); clients[i] = connect(f, i + 1);
                ok(clients[i].request(Message.of("LOGIN", "user", "chi", "password", "demo1234")));
                ok(clients[i].request(Message.of("WATCH", "auction", "*")));
            }
            run("ba phiên demo có danh mục phù hợp", () -> {
                Map<String, String> demo = Map.of("Máy ảnh Canon AE-1 Program", "Đồ công nghệ", "Đồng hồ Seiko 5 Automatic", "Đồng hồ & Trang sức",
                        "Đàn guitar Yamaha FG-180", "Nghệ thuật & Sưu tầm");
                for (Map<String, String> row : clients[primary.node().id - 1].request(new Message("LIST")).rows) {
                    equal(demo.get(row.get("name")), row.get("category"), "Danh mục demo"); expected.put(row.get("id"), row.get("category"));
                }
                equal(3, expected.size(), "Có đủ ba phiên demo"); categoryViews(clients, expected);
            });
            run("danh mục lạ bị từ chối trên cả ba server", () -> {
                long index = primary.node().status().lastIndex();
                for (Client c : clients) for (String invalid : List.of("Không hợp lệ", " ", "đồ công nghệ"))
                    equal("BAD_REQUEST", c.request(categoryCreate(invalid)).get("code"), "Không ghi danh mục lạ");
                equal(index, primary.node().status().lastIndex(), "Không thêm dòng cho CREATE lỗi");
            });
            Client forwarded = clients[primary.node().id % 3];
            run("CREATE chuyển tiếp, LIST/WATCH/UPDATE có đủ năm danh mục", () -> {
                for (String category : Auction.CATEGORIES) {
                    Message reply = forwarded.request(categoryCreate(category)); ok(reply); String id = reply.get("auction"); expected.put(id, category);
                    for (Client client : clients) equal(category, client.push("UPDATE", id).get("category"), "UPDATE tạo mới giữ danh mục");
                }
                for (String category : Arrays.asList(null, "")) {
                    Message reply = forwarded.request(categoryCreate(category)); ok(reply); String id = reply.get("auction"); expected.put(id, "Khác");
                    for (Client client : clients) equal("Khác", client.push("UPDATE", id).get("category"), "Thiếu hoặc rỗng dùng Khác");
                }
                categoryViews(clients, expected);
                Client bidder = connect(f, primary.node().id % 3 + 1);
                ok(bidder.request(Message.of("LOGIN", "user", "an", "password", "demo1234")));
                String id = expected.keySet().stream().skip(3).findFirst().orElseThrow();
                ok(bidder.request(command("BID", "auction", id, "amount", 100)));
                for (Client client : clients) equal(expected.get(id), client.push("UPDATE", id).get("category"), "UPDATE đặt giá giữ danh mục");
            });
            List<String> beforeRestart = new ArrayList<>();
            for (int i = 1; i <= 3; i++) beforeRestart.add(Files.readString(f.dir().resolve("s" + i).resolve("auction.log")));
            for (Client client : opened) client.close();
            for (int i = 0; i < 3; i++) { servers[i].close(); servers[i] = null; }
            for (int i = 0; i < 3; i++) servers[i] = new AuctionServer(i + 1, config, f.dir().resolve("s" + (i + 1)));
            await("bầu chủ sau khi khởi động lại", 20000, () -> Arrays.stream(servers).anyMatch(v -> v.node().isPrimary()));
            run("khởi động lại giữ danh mục trên ba bản sao và không sửa nhật ký cũ", () -> {
                for (int i = 0; i < 3; i++) {
                    check(servers[i].node().awaitCaughtUp(5000), "Áp dụng xong sau khởi động lại"); clients[i] = connect(f, i + 1);
                    ok(clients[i].request(Message.of("LOGIN", "user", "chi", "password", "demo1234")));
                    ok(clients[i].request(Message.of("WATCH", "auction", "*")));
                    check(Files.readString(f.dir().resolve("s" + (i + 1)).resolve("auction.log")).startsWith(beforeRestart.get(i)), "Giữ nguyên tiền tố nhật ký");
                }
                categoryViews(clients, expected);
                Client bidder = connect(f, 1); ok(bidder.request(Message.of("LOGIN", "user", "binh", "password", "demo1234")));
                String id = expected.keySet().stream().skip(3).findFirst().orElseThrow();
                ok(bidder.request(command("BID", "auction", id, "amount", 110)));
                for (Client client : clients) equal(expected.get(id), client.push("UPDATE", id).get("category"), "UPDATE sau khởi động lại giữ danh mục");
                categoryViews(clients, expected);
            });
        } finally {
            for (Client client : opened) client.close();
            for (AuctionServer server : servers) if (server != null) server.close();
        }
    }
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("category")) { categoryTest(); return; }
        TestKit.Fixture f = fixture(tempDir("server"), 7231, 7331);
        if (args.length > 0 && args[0].equals("multicast")) {
            run("multicast host 127.0.0.1", () -> multicast(f, "127.0.0.1"));
            String host = args.length > 1 ? args[1] : InetAddress.getLocalHost().getHostAddress();
            run("multicast host LAN " + host, () -> multicast(f, host));
            return;
        }
        AuctionServer[] servers = new AuctionServer[3];
        try {
            for (int i = 0; i < 3; i++) { Path data = f.dir().resolve("s" + (i + 1)); LogStore.initialize(data); servers[i] = new AuctionServer(i + 1, f.config(), data); }
            await("bầu chủ", 20000, () -> Arrays.stream(servers).filter(s -> s.node().isPrimary()).count() == 1);
            AuctionServer primary = Arrays.stream(servers).filter(s -> s.node().isPrimary()).findFirst().orElseThrow();
            int primaryId = primary.node().status().id(), backupId = primaryId % 3 + 1;
            await("khởi tạo nhiệm kỳ", 10000, () -> {
                try { return clockGate(primary) == primary.node().status().term(); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            Client seller = connect(f, backupId);
            run("đăng ký gửi lại, đăng nhập và STATUS", () -> {
                Message register = command("REGISTER", "user", "seller", "password", PASSWORD);
                ok(seller.request(register)); ok(seller.request(register));
                equal("NAME_TAKEN", seller.request(command("REGISTER", "user", "seller", "password", PASSWORD)).get("code"), "Tên trùng với op khác");
                login(seller, "seller"); equal("FORBIDDEN", seller.request(new Message("STATUS")).get("code"), "STATUS chỉ cho ADMIN");
                Client admin = connect(f, primaryId);
                ok(admin.request(Message.of("LOGIN", "user", "admin", "password", "test-admin-123")));
                ok(admin.request(new Message("STATUS")));
                long users = Files.readAllLines(f.dir().resolve("s" + primaryId).resolve("auction.log")).stream().filter(line -> line.contains("name=seller")).count();
                equal(1L, users, "Chỉ một dòng USER cho đăng ký gửi lại");
            });
            Client an = connect(f, backupId), binh = connect(f, primaryId), outsider = connect(f, primaryId);
            for (var entry : Map.of("an", an, "binh", binh).entrySet()) {
                ok(entry.getValue().request(command("REGISTER", "user", entry.getKey(), "password", PASSWORD))); login(entry.getValue(), entry.getKey());
            }
            if (args.length > 0 && args[0].equals("slow")) {
                crossServerAccounts(f, primaryId, backupId);
                longOutage(f, servers, seller, primaryId, backupId);
                return;
            }
            run("50 lần CREATE rồi WATCH và HISTORY ngay ở hai server khác", () -> crossServerAuctions(f, primaryId));
            run("khóa đăng nhập sau năm lần sai", () -> {
                Client bad = connect(f, backupId);
                for (int i = 0; i < 5; i++) equal("BAD_LOGIN", bad.request(Message.of("LOGIN", "user", "an", "password", "wrong")).get("code"), "Sai mật khẩu");
                equal("LOCKED", bad.request(Message.of("LOGIN", "user", "an", "password", PASSWORD)).get("code"), "Đã khóa");
            });
            run("gói lỗi, quá lớn và chưa đăng nhập", () -> {
                equal("LOGIN_REQUIRED", outsider.request(command("BID", "auction", "x", "amount", 100)).get("code"), "Chưa đăng nhập");
                for (boolean oversized : new boolean[]{true, false}) {
                    try (SSLSocket s = f.clientTls().connect(f.config().nodes.get(backupId).clientAddress(), 5000)) {
                        s.setSoTimeout(5000); DataInputStream in = new DataInputStream(s.getInputStream()); Message.read(in, Message.MAX);
                        DataOutputStream out = new DataOutputStream(s.getOutputStream());
                        if (oversized) out.writeInt(Message.MAX_FROM_CLIENT + 1);
                        else { byte[] body = "BID\nbroken\n".getBytes(java.nio.charset.StandardCharsets.UTF_8); out.writeInt(body.length); out.write(body); }
                        out.flush();
                        try { Message.read(in, Message.MAX); throw new AssertionError("Phải ngắt gói lỗi"); }
                        catch (EOFException | SocketException expected) { }

                    }
                }
                ok(outsider.request(command("REGISTER", "user", "outsider", "password", PASSWORD)));
                login(outsider, "outsider");
                equal("PONG", seller.request(new Message("PING")).type, "Server vẫn sống");
                equal("BAD_REQUEST", an.request(command("BID", "auction", "x", "amount", "invalid")).get("code"), "Số sai qua server phụ");
            });
            run("bù giờ xong trước khi chốt", () -> {
                var field = AuctionServer.class.getDeclaredField("service"); field.setAccessible(true); AuctionService svc = (AuctionService) field.get(primary);
                var gate = AuctionService.class.getDeclaredField("clockReadyTerm"); gate.setAccessible(true); gate.setLong(svc, -1);
                String id = create(seller, 5); Thread.sleep(5500);
                equal("RUNNING", seller.request(Message.of("WATCH", "auction", id)).get("state"), "Chưa bù giờ thì chưa chốt");
                Message pendingBid = command("BID", "auction", id, "amount", 100);
                equal("RETRY", an.request(pendingBid).get("code"), "chưa bù giờ không kết luận CLOSED");
                equal("RETRY", seller.request(command("CANCEL", "auction", id)).get("code"), "CANCEL hết giờ cũng chờ bù");
                String cachedOp = UUID.randomUUID().toString();
                equal("CLOSED", primary.node().submit("BID", Message.of("", "auction", id, "user", "an", "amount", 100, "op", cachedOp).fields).get(5, TimeUnit.SECONDS).get("code"), "Chuẩn bị kết quả hết giờ đã nhớ");
                equal("RETRY", an.request(Message.of("BID", "auction", id, "amount", 100, "op", cachedOp)).get("code"), "cả kết quả nhớ lại cũng chờ bù giờ");
                svc.onBecamePrimary();
                ok(an.request(pendingBid));
                Client atPrimary = connect(f, primaryId); login(atPrimary, "seller");
                Message state = atPrimary.request(Message.of("WATCH", "auction", id));
                equal("RUNNING", state.get("state"), "Được bù giờ");
                check(state.num("remainMs") > 10000, "Còn thời gian kết nối lại");
                AuctionBook pending = new AuctionBook();
                pending.apply(LogEntry.create(1, 1, System.currentTimeMillis() - 6000, "CREATE",
                        Message.of("", "user", "seller", "name", "Chờ bù giờ", "desc", "", "startPrice", 100, "step", 10,
                                "delayMs", 0, "durationMs", 5000, "extendMs", 0).fields, LogEntry.GENESIS));
                try (AuctionService failed = new AuctionService(servers[backupId - 1].node(), pending, f.config())) {
                    failed.onBecamePrimary(); // Server phụ từ chối EXTEND bằng RETRY.
                    equal(servers[backupId - 1].node().status().term(), gate.getLong(failed), "Lỗi bù giờ vẫn mở cổng đồng hồ");
                }
            });
            run("chuyển lệnh, danh tính, thông báo và chốt trên ba server", () -> {
                String id = create(seller, 5);
                ok(an.request(Message.of("WATCH", "auction", id))); ok(binh.request(Message.of("WATCH", "auction", id)));
                ok(an.request(command("BID", "auction", id, "amount", 100, "actor", "seller", "user", "seller", "command", "CANCEL")));
                equal("an", seller.request(Message.of("WATCH", "auction", id)).get("leader"), "Không giả mạo actor/user/command");
                an.push("UPDATE", id); binh.push("UPDATE", id);
                ok(binh.request(command("BID", "auction", id, "amount", 110)));
                equal("binh", an.push("OUTBID", id).get("winner"), "Đúng người vượt giá");
                equal("binh", binh.push("WON", id).get("winner"), "Người thắng nhận WON"); an.push("LOST", id);
                Client reconnected = connect(f, primaryId); login(reconnected, "binh");
                Message replayed = reconnected.push("WON", id);
                check(!replayed.get("version").isEmpty(), "Kết quả gửi lại sau LOGIN có version");
                check(an.observed.stream().noneMatch(m -> m.get("id").equals(id) && m.type.equals("WON")), "Người thua không nhận WON");
                check(binh.observed.stream().noneMatch(m -> m.get("id").equals(id) && Set.of("LOST", "OUTBID").contains(m.type)), "Người dẫn đầu không nhận LOST/OUTBID");
                check(seller.observed.stream().noneMatch(m -> m.get("id").equals(id) && Set.of("WON", "LOST", "OUTBID").contains(m.type)), "Người bán không nhận thông báo của người mua");
                check(outsider.pushes.stream().noneMatch(m -> Set.of("WON", "LOST", "OUTBID", "UPDATE").contains(m.type)), "Người ngoài không nhận thông báo riêng");
                for (int i = 1; i <= 3; i++) {
                    Client c = connect(f, i); login(c, "seller");
                    equal("ENDED", c.request(Message.of("WATCH", "auction", id)).get("state"), "Chốt trên server " + i);
                }
            });
            run("hai kết nối gửi lại cùng op", () -> {
                Client first = connect(f, primaryId), second = connect(f, primaryId);
                login(first, "an"); login(second, "an"); String id = create(seller, 120), op = UUID.randomUUID().toString();
                try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                    CountDownLatch start = new CountDownLatch(1);
                    List<Future<Message>> replies = new ArrayList<>();
                    for (Client c : List.of(first, second)) replies.add(pool.submit(() -> {
                        start.await(); return c.request(Message.of("BID", "auction", id, "amount", 100, "op", op));
                    }));
                    start.countDown(); Message one = replies.get(0).get(), two = replies.get(1).get();
                    ok(one); ok(two); equal(one.get("index"), two.get("index"), "Cùng lượt đã ghi");
                    equal("1", seller.request(Message.of("WATCH", "auction", id)).get("bids"), "Chỉ tính một lần");
                }
            });
            if (args.length == 0 || !args[0].equals("quick")) run("200 luồng cùng giá chỉ một lượt được nhận", () -> {
                List<Client> clients = new ArrayList<>();
                seedUsers(primary, "bidder", 200);
                try (ExecutorService setup = Executors.newFixedThreadPool(12)) {
                    List<Future<Client>> ready = new ArrayList<>();
                    for (int i = 0; i < 200; i++) { final int n = i;
                        ready.add(setup.submit(() -> { Client c = connect(f, n % 3 + 1); login(c, "bidder" + n); return c; }));
                    }
                    for (Future<Client> task : ready) clients.add(task.get());
                }
                String id = create(seller, 120); CountDownLatch start = new CountDownLatch(1);
                try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                    List<Future<Message>> results = new ArrayList<>();
                    for (Client c : clients) results.add(pool.submit(() -> { start.await(); return c.request(command("BID", "auction", id, "amount", 100)); }));
                    start.countDown(); int accepted = 0;
                    for (Future<Message> result : results) { Message m = result.get(20, TimeUnit.SECONDS); if (m.type.equals("OK")) accepted++; else equal("TOO_LOW", m.get("code"), "Lượt còn lại trùng giá"); }
                    equal(1, accepted, "Chỉ một người được nhận");
                }
            });
            run("hạn mức, op và client không đọc", () -> limits(f, primary, seller, an, primaryId));
            run("khóa đoán mật khẩu song song", () -> parallelLogin(f, primary, primaryId));
            run("gia hạn qua socket thật", () -> extension(f, primary, seller, an));
            run("giữ mười kết nối tài khoản mới nhất", () -> accountConnections(f, primary, primaryId));
            run("hạn đăng nhập năm phút", () -> loginDeadline(f, primary, primaryId));
            run("WATCH đọc lại sau khi theo dõi", () -> watchRace(f, primary, seller, primaryId));
            run("đăng nhập đúng đồng thời không bị LOCKED", () -> correctParallelLogin(f, primary, primaryId));
            run("giới hạn IP từ cấu hình", () -> configuredIpLimit(f, primary));
            run("nhật ký không chứa mật khẩu", () -> {
                for (int i = 1; i <= 3; i++) {
                    String log = Files.readString(f.dir().resolve("s" + i).resolve("auction.log"));
                    check(!log.contains(PASSWORD) && !log.contains("test-admin-123") && !log.contains("password="), "Không ghi mật khẩu");
                }
            });
            run("multicast host 127.0.0.1", () -> multicast(f, "127.0.0.1"));
            String lan = Collections.list(NetworkInterface.getNetworkInterfaces()).stream().filter(n -> { try { return n.isUp() && n.supportsMulticast() && !n.isLoopback(); } catch (SocketException e) { return false; } })
                    .flatMap(n -> Collections.list(n.getInetAddresses()).stream()).filter(a -> a instanceof Inet4Address && !a.isLoopbackAddress()).map(InetAddress::getHostAddress).findFirst().orElseThrow();
            run("multicast host LAN " + lan, () -> multicast(f, lan));
        } finally {
            for (Client c : opened) c.close();
            for (AuctionServer s : servers) if (s != null) s.close();
        }
    }
}
