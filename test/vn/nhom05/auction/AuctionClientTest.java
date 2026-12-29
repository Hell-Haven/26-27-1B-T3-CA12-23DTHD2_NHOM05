package vn.nhom05.auction;

import vn.nhom05.auction.client.AuctionClient;
import vn.nhom05.auction.common.*;
import vn.nhom05.auction.cluster.LogStore;
import vn.nhom05.auction.server.AuctionServer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.lang.reflect.*;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLServerSocket;
import java.io.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Mặc định tự dựng cụm TLS riêng để chạy độc lập, không phụ thuộc cụm trình diễn. */
public final class AuctionClientTest {
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            Path dir = Path.of(args[0]);
            runCases(Config.load(dir.resolve("client.properties")), Tls.forClient(dir.resolve("server.crt")));
            return;
        }
        if (System.getProperty("test.work") == null) System.setProperty("test.work", "build/tests");
        Path root = TestKit.tempDir("auction-client");
        TestKit.Fixture fixture = TestKit.fixture(root.resolve("config"), 7211, 7311);
        loginRecoveryTests(fixture);
        List<AuctionServer> servers = new ArrayList<>();
        try {
            for (int id = 1; id <= 3; id++) LogStore.initialize(root.resolve("server" + id));
            for (int id = 1; id <= 3; id++)
                servers.add(new AuctionServer(id, fixture.config(), root.resolve("server" + id)));
            TestKit.await("cụm tự dựng bầu Server chủ", 20000,
                () -> servers.stream().anyMatch(server -> server.node().isPrimary()));
            runCases(fixture.config(), fixture.clientTls());
        } finally {
            // Dọn cả những server đã khởi động nếu việc tạo server tiếp theo hoặc ca thử bị lỗi.
            for (int i = servers.size() - 1; i >= 0; i--) servers.get(i).close();
        }
        System.out.println("ĐẠT: đã tắt cả ba server của cụm thử");
    }

    private static void loginRecoveryTests(TestKit.Fixture fixture) throws Exception {
        AtomicInteger attempts = new AtomicInteger(), losses = new AtomicInteger();
        try (SSLServerSocket listener = fixture.serverTls().listen(fixture.config().nodes.get(1).clientAddress(), false)) {
            Thread server = Thread.ofVirtual().start(() -> {
                while (!listener.isClosed()) {
                    try (SSLSocket socket = (SSLSocket) listener.accept()) {
                        DataInputStream input = new DataInputStream(socket.getInputStream());
                        while (true) {
                            Message request = Message.read(input, Message.MAX_FROM_CLIENT);
                            if (request.type.equals("LOGIN")) {
                                // Cắt TLS sau khi nhận LOGIN, trước phản hồi để tái hiện IOException chắc chắn.
                                if (attempts.incrementAndGet() == 1) break;
                                Message.of("LOST", "id", "same-auction", "version", 10).write(socket.getOutputStream());
                                Message.of("OK", "rid", request.get("rid"), "user", request.get("user"), "role", "USER")
                                    .write(socket.getOutputStream());
                            } else Message.of("PONG", "rid", request.get("rid")).write(socket.getOutputStream());
                        }
                    } catch (IOException ignored) {}
                }
            });
            Config single = Config.of(fixture.dir(), List.of(fixture.config().nodes.get(1)), Map.of());
            try (AuctionClient client = new AuctionClient(single, fixture.clientTls(), 1, new AuctionClient.Listener() {
                @Override public void onMessage(Message m) { if (m.type.equals("LOST")) losses.incrementAndGet(); }
            })) {
                client.start();
                client.request(new Message("PING"));
                long start = System.nanoTime();
                client.login("first", "test-password");
                check(attempts.get() >= 2 && client.user().equals("first")
                    && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(8), "LOGIN tự gửi lại sau IOException trong hạn 8 giây");
                check(losses.get() == 1, "tài khoản đầu nhận LOST");
                client.login("first", "test-password");
                check(losses.get() == 1, "cùng tài khoản không nhận LOST trùng");
                client.login("second", "test-password");
                check(losses.get() == 2 && client.user().equals("second"), "đổi tài khoản vẫn nhận LOST cùng phiên/version");
            } finally {
                listener.close(); server.interrupt(); server.join(2000);
            }
        }
    }

    private static void runCases(Config config, Tls tls) throws Exception {
        versionAndNotificationTests(config, tls);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Map<String, List<String>> results = new ConcurrentHashMap<>();
        try (AuctionClient seller = new AuctionClient(config, tls, 1, null);
             AuctionClient bidder = new AuctionClient(config, tls, 2, new AuctionClient.Listener() {
                 @Override public void onMessage(Message m) {
                     if (Set.of("WON", "LOST").contains(m.type))
                         results.computeIfAbsent(m.get("id"), k -> new CopyOnWriteArrayList<>()).add(m.type);
                 }
             })) {
            seller.start(); bidder.start();
            seller.register("s_" + suffix, "thu_nghiem_123");
            seller.login("s_" + suffix, "thu_nghiem_123");
            bidder.register("b_" + suffix, "thu_nghiem_123");
            bidder.login("b_" + suffix, "thu_nghiem_123");
            check(seller.online() && bidder.online(), "Kết nối và đăng nhập TLS");
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> calls = new ArrayList<>();
                for (int i = 0; i < 100; i++) calls.add(workers.submit(() -> {
                    try { if (!seller.request(new Message("PING")).type.equals("PONG")) throw new AssertionError(); }
                    catch (Exception e) { throw new RuntimeException(e); }
                }));
                for (Future<?> call : calls) call.get(10, TimeUnit.SECONDS);
            }
            check(true, "100 yêu cầu đồng thời không trộn khung hay nhầm rid");
            String auction = seller.command(Message.of("CREATE", "name", "Thử thư viện", "desc", "", "startPrice", 1,
                "step", 1, "durationSec", 5, "delaySec", 0)).get("auction");
            for (int attempt = 0; ; attempt++) {
                try { bidder.watch(auction); break; }
                catch (AuctionClient.ServerException e) {
                    if (!e.code.equals("NOT_FOUND") || attempt >= 30) throw e;
                    Thread.sleep(100);
                }
            }
            Message bid = Message.of("BID", "auction", auction, "amount", 2);
            Message first = bidder.command(bid), second = bidder.command(bid);
            check(first.get("index").equals(second.get("index")) && !bid.get("op").isEmpty(), "Gửi lại giữ nguyên op và kết quả");
            check(bidder.request(Message.of("HISTORY", "auction", auction)).rows.size() == 1, "Lịch sử không ghi trùng");
            try { bidder.command(Message.of("BID", "auction", auction, "amount", 1)); throw new AssertionError("Thiếu lỗi"); }
            catch (AuctionClient.ServerException expected) { check(!expected.code.isEmpty(), "Giữ mã lỗi server"); }
            bidder.unwatch(auction);
            // Giả lập WATCH bị mất phản hồi trước khi biết mã không tồn tại.
            Field watches = AuctionClient.class.getDeclaredField("watches"); watches.setAccessible(true);
            @SuppressWarnings("unchecked") Set<String> remembered = (Set<String>) watches.get(bidder);
            remembered.add("khong_ton_tai");
            Field socket = AuctionClient.class.getDeclaredField("socket"); socket.setAccessible(true);
            SSLSocket old = (SSLSocket) socket.get(bidder); old.close();
            TestKit.await("bỏ WATCH sai và nối lại", 15000,
                () -> bidder.online() && !remembered.contains("khong_ton_tai"));
            check(bidder.request(new Message("PING")).type.equals("PONG"), "WATCH sai không làm lặp ngắt kết nối");
            String missed = seller.command(Message.of("CREATE", "name", "Chốt khi mất mạng", "desc", "", "startPrice", 1,
                "step", 1, "durationSec", 5, "delaySec", 0)).get("auction");
            bidder.watch(missed);
            bidder.command(Message.of("BID", "auction", missed, "amount", 2));
            Field identity = AuctionClient.class.getDeclaredField("identity"); identity.setAccessible(true);
            java.util.concurrent.locks.ReentrantLock gate = (java.util.concurrent.locks.ReentrantLock) identity.get(bidder);
            gate.lock();
            try {
                ((SSLSocket) socket.get(bidder)).close();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (!seller.watch(missed).get("state").equals("ENDED")) {
                    if (System.nanoTime() >= deadline) throw new AssertionError("Phiên chưa chốt");
                    Thread.sleep(100);
                }
                check(results.getOrDefault(missed, List.of()).isEmpty(), "mất kết nối đúng lúc phiên chốt");
            } finally { gate.unlock(); }
            TestKit.await("phát lại WON sau LOGIN", 15000, () -> results.containsKey(missed) && bidder.online());
            check(results.get(missed).equals(List.of("WON")), "nối lại nhận đúng một WON");
            ((SSLSocket) socket.get(bidder)).close();
            TestKit.await("nối lại lần hai", 15000, () -> bidder.online() && socketValue(socket, bidder) != null);
            Thread.sleep(1000);
            check(results.get(missed).equals(List.of("WON")), "LOGIN phát lại không báo WON lần hai");
        }
        System.out.println("ĐẠT: đóng client và kết thúc chương trình");
    }
    private static Object socketValue(Field field, AuctionClient client) {
        try { SSLSocket socket = (SSLSocket) field.get(client); return socket == null || socket.isClosed() ? null : socket; }
        catch (IllegalAccessException e) { throw new AssertionError(e); }
    }
    private static void versionAndNotificationTests(Config config, Tls tls) throws Exception {
        List<Message> delivered = new CopyOnWriteArrayList<>();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        try (AuctionClient client = new AuctionClient(config, tls, 1, new AuctionClient.Listener() {
            @Override public void onMessage(Message m) {
                if (m.get("id").equals("race") && m.get("version").equals("1")) {
                    entered.countDown();
                    try { release.await(2, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                delivered.add(m);
            }
        })) {
            Method notify = AuctionClient.class.getDeclaredMethod("notifyMessage", Message.class); notify.setAccessible(true);
            Method remember = AuctionClient.class.getDeclaredMethod("rememberVersions", Message.class); remember.setAccessible(true);
            try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<?> first = threads.submit(() -> invoke(notify, client, Message.of("UPDATE", "id", "race", "version", 1)));
                check(entered.await(2, TimeUnit.SECONDS), "listener nhận bản đầu");
                Future<?> second = threads.submit(() -> invoke(notify, client, Message.of("UPDATE", "id", "race", "version", 2)));
                Thread.sleep(50);
                check(!second.isDone(), "kiểm tra version và listener dùng chung một khóa");
                release.countDown(); first.get(); second.get();
            } finally { release.countDown(); }
            check(delivered.get(0).num("version") == 1 && delivered.get(1).num("version") == 2,
                "hai luồng không giao bản cũ sau bản mới");
            Message reply = Message.of("OK", "id", "reply", "version", 10);
            reply.rows.add(Message.of("", "id", "row", "version", 20).fields);
            remember.invoke(client, reply);
            int before = delivered.size();
            notify.invoke(client, Message.of("UPDATE", "id", "reply", "version", 9));
            notify.invoke(client, Message.of("UPDATE", "id", "row", "version", 19));
            check(delivered.size() == before, "ghi nhớ version từ trả lời và các dòng LIST");
            for (String type : List.of("WON", "LOST", "OUTBID")) {
                Message notification = Message.of(type, "id", "reply", "version", 8);
                notify.invoke(client, notification); notify.invoke(client, notification);
            }
            check(delivered.size() == before + 3, "kết quả phát lại chỉ báo một lần theo loại/id/version");
        }
    }
    private static void invoke(Method method, AuctionClient target, Message message) {
        try { method.invoke(target, message); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static void check(boolean value, String text) {
        if (!value) throw new AssertionError(text);
        System.out.println("ĐẠT: " + text);
    }
}
