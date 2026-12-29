package vn.nhom05.auction;

import vn.nhom05.auction.auction.*;
import vn.nhom05.auction.client.AuctionClient;
import vn.nhom05.auction.cluster.*;
import vn.nhom05.auction.common.*;
import vn.nhom05.auction.tools.VerifyLog;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Giết đột ngột đúng PID do kiểm thử tạo; không dùng lệnh tắt java hàng loạt. */
public final class ChaosTest {
    private final Process[] processes = new Process[3];
    private final List<AuctionClient> clients = new ArrayList<>();
    private final ExecutorService bidders = Executors.newFixedThreadPool(4);
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicLong price = new AtomicLong(1000);
    private final Map<String, Long> acknowledged = new ConcurrentHashMap<>();
    private final Queue<Throwable> failures = new ConcurrentLinkedQueue<>();
    private final Path root;
    private final TestKit.Fixture fixture;
    private String auction;
    private ChaosTest() throws Exception {
        root = TestKit.tempDir("chaos"); fixture = TestKit.fixture(root.resolve("config"), 7221, 7321);
        for (int i = 0; i < 3; i++) { LogStore.initialize(data(i)); start(i); }
    }
    private Path data(int i) { return root.resolve("server" + (i + 1)); }
    private void start(int i) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        if (!Files.exists(Path.of(java))) java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        processes[i] = new ProcessBuilder(java, "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"),
                "vn.nhom05.auction.server.AuctionServer", "" + (i + 1), fixture.dir().toString(), data(i).toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(root.resolve("process" + (i + 1) + ".txt").toFile())).start();
    }
    private void kill(int i) throws Exception {
        if (processes[i] != null) {
            processes[i].destroyForcibly();
            TestKit.check(processes[i].waitFor(10, TimeUnit.SECONDS), "PID chưa dừng");
            processes[i] = null;
        }
    }
    private Message receive(SSLSocket s, Message request) throws Exception {
        String rid = UUID.randomUUID().toString(); request.put("rid", rid).write(s.getOutputStream());
        DataInputStream in = new DataInputStream(s.getInputStream());
        while (true) { Message m = Message.read(in, Message.MAX); if (m.get("rid").equals(rid)) return m; }
    }
    private int findPrimary() {
        for (int i = 0; i < 3; i++) {
            if (processes[i] == null || !processes[i].isAlive()) continue;
            try (SSLSocket s = fixture.clientTls().connect(fixture.config().nodes.get(i + 1).clientAddress(), 700)) {
                s.setSoTimeout(1500);
                Message login = receive(s, Message.of("LOGIN", "user", "admin", "password", "test-admin-123"));
                if (login.isError()) continue;
                Message status = receive(s, new Message("STATUS"));
                if (!status.isError() && status.get("role").equals("PRIMARY")) return i;
            } catch (Exception ignored) { /* server đang bầu hoặc vừa bị dừng */ }
        }
        return -1;
    }
    private int waitPrimary() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) { int p = findPrimary(); if (p >= 0) return p; Thread.sleep(100); }
        throw new AssertionError("Không có Server chủ; xem " + root);
    }
    private AuctionClient client(int preferred) throws Exception {
        AuctionClient c = new AuctionClient(fixture.config(), fixture.clientTls(), preferred, null);
        clients.add(c); c.start(); TestKit.await("client kết nối", 10000, c::online); return c;
    }
    private void scenario() throws Exception {
        waitPrimary();
        AuctionClient seller = client(1); seller.login("admin", "test-admin-123");
        auction = seller.command(Message.of("CREATE", "name", "Phiên thử sự cố", "desc", "", "startPrice", 1,
                "step", 1, "durationSec", 60, "delaySec", 0)).get("auction");
        for (int i = 0; i < 4; i++) {
            final AuctionClient c = client(i % 3 + 1);
            String user = "bidder" + i;
            c.register(user, "test-user-123"); c.login(user, "test-user-123");
            bidders.submit(() -> {
                while (running.get()) {
                    String op = UUID.randomUUID().toString();
                    try {
                        Message reply = c.command(Message.of("BID", "auction", auction, "amount", price.incrementAndGet(), "op", op));
                        TestKit.equal("OK", reply.type, "kết quả đặt giá");
                        acknowledged.put(op, reply.num("index"));
                    } catch (AuctionClient.ServerException e) {
                        if (!Set.of("TOO_LOW", "ALREADY_LEADING", "RETRY").contains(e.code)) failures.add(new AssertionError("Lỗi đặt giá " + e.code));
                    } catch (IOException ignored) { /* chưa biết kết quả, không tính vào tập OK */ }
                    catch (Throwable e) { failures.add(e); }
                    try { Thread.sleep(30); } catch (InterruptedException e) { return; }
                }
            });
        }
        for (int round = 1; round <= 10; round++) {
            int before = acknowledged.size();
            TestKit.await("có lượt OK trước vòng " + round, 40000, () -> acknowledged.size() > before);
            Thread.sleep(180);
            int primary = waitPrimary(); kill(primary);
            // Để hai server còn lại thật sự bầu chủ mới trước khi khởi động lại chủ cũ.
            int replacement = waitPrimary(); TestKit.check(replacement != primary, "chủ mới khác PID vừa giết");
            start(primary);
            System.out.printf("ĐẠT vòng giết chủ %d/10, số op đã nhận OK=%d%n", round, acknowledged.size());
        }
        running.set(false); bidders.shutdown();
        TestKit.check(bidders.awaitTermination(40, TimeUnit.SECONDS), "client đặt giá chưa dừng");
        TestKit.check(failures.isEmpty(), "lỗi client: " + failures.peek());
        for (AuctionClient c : clients) if (c.user().startsWith("bidder")) c.close();
        waitPrimary();
        TestKit.await("cụm tự chốt một người thắng", 90000, () -> {
            try { return seller.request(Message.of("WATCH", "auction", auction)).get("state").equals("ENDED"); }
            catch (Exception e) { return false; }
        });
        TestKit.await("ba nhật ký hội tụ", 20000, () -> {
            try { return Files.mismatch(data(0).resolve("auction.log"), data(1).resolve("auction.log")) == -1
                    && Files.mismatch(data(1).resolve("auction.log"), data(2).resolve("auction.log")) == -1; }
            catch (IOException e) { return false; }
        });
        List<LogEntry> entries = VerifyLog.read(data(0));
        AuctionBook book = new AuctionBook();
        Map<String, Integer> successful = new HashMap<>();
        for (LogEntry e : entries) if (!e.type().equals("PRIMARY")) {
            Message result = book.apply(e);
            if (e.type().equals("BID") && !result.isError() && result.num("index") == e.index()) {
                successful.merge(e.get("op"), 1, Integer::sum);
                Long index = acknowledged.get(e.get("op"));
                if (index != null) TestKit.equal(index, result.num("index"), "index của lượt OK được giữ");
            }
        }
        for (String op : acknowledged.keySet()) TestKit.equal(1, successful.getOrDefault(op, 0), "lượt OK còn đủ và đúng một lần");
        Auction a = book.auction(auction);
        TestKit.check(a != null && !a.leader().isEmpty(), "có một người thắng");
        TestKit.equal(Auction.State.ENDED, a.state(), "cụm đã ghi kết thúc phiên");
        TestKit.equal(a.leader(), book.bids(auction, 1).getFirst().user(), "người thắng là người có giá cuối");
        System.out.printf("ĐẠT %d lượt đã báo OK còn đủ, đúng một lần; ba nhật ký giống nhau. Dữ liệu: %s%n", acknowledged.size(), root);
    }
    public static void main(String[] args) throws Exception {
        ChaosTest test = new ChaosTest();
        try { TestKit.run("10 vòng giết đột ngột Server chủ", test::scenario); }
        finally {
            test.running.set(false); test.clients.forEach(AuctionClient::close); test.bidders.shutdownNow();
            for (int i = 0; i < 3; i++) test.kill(i);
        }
    }
}
