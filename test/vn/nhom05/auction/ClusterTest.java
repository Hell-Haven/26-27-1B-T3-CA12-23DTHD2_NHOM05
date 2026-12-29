package vn.nhom05.auction;

import vn.nhom05.auction.cluster.*;
import vn.nhom05.auction.common.*;
import vn.nhom05.auction.server.AuctionServer;
import vn.nhom05.auction.client.AuctionClient;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Cụm thật qua TLS, ba ReplicaNode trong một JVM để quan sát đầy đủ trạng thái. */
public final class ClusterTest {
    private final ReplicaNode[] nodes = new ReplicaNode[3];
    private final List<List<String>> applied = new ArrayList<>();
    private final TestKit.Fixture fixture;
    private final Path root;
    private ClusterTest(boolean startCluster) throws Exception {
        root = TestKit.tempDir("cluster"); fixture = TestKit.fixture(root.resolve("config"), 7221, 7321);
        for (int i = 0; i < 3; i++) { applied.add(new CopyOnWriteArrayList<>()); LogStore.initialize(data(i)); if (startCluster) start(i); }
    }
    private Path data(int i) { return root.resolve("server" + (i + 1)); }
    private void start(int i) throws Exception {
        nodes[i] = new ReplicaNode(i + 1, fixture.config(), fixture.serverTls(), new LogStore(data(i)), e -> {
            applied.get(i).add(e.get("op")); return Message.of("OK", "op", e.get("op"));
        });
        nodes[i].start(m -> Message.error("RETRY", "thử"), () -> { }, () -> { });
    }
    private void stop(int i) { ReplicaNode old = nodes[i]; nodes[i] = null; if (old != null) old.close(); }
    private int primary() {
        int result = -1;
        for (int i = 0; i < 3; i++) if (nodes[i] != null && nodes[i].isPrimary()) {
            TestKit.check(result == -1, "chỉ có một Server chủ sẵn sàng"); result = i;
        }
        return result;
    }
    private int waitPrimary() throws Exception {
        TestKit.await("bầu Server chủ", 20000, () -> primary() >= 0); return primary();
    }
    private void submit(String op) throws Exception {
        int p = waitPrimary();
        TestKit.equal("OK", nodes[p].submit("TEST", Map.of("op", op)).get(8, TimeUnit.SECONDS).type, "đã xác nhận");
    }
    private List<String> lines(int i) {
        try { return Files.readAllLines(data(i).resolve("auction.log")); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    private Message rpc(Message request) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try (SSLSocket s = fixture.serverTls().connect(fixture.config().nodes.get(1).peerAddress(), 2000)) {
                s.setSoTimeout(3000); request.write(s.getOutputStream());
                return Message.read(new DataInputStream(s.getInputStream()), Message.MAX);
            } catch (IOException e) {
                // Khi máy bận, bắt tay TLS có thể chậm; gửi lại VOTE/APPEND không làm đổi kết quả.
                if (attempt >= 2) throw e;
                Thread.sleep(50);
            }
        }
    }
    private Message vote(long term, int candidate) throws Exception {
        return rpc(Message.of("VOTE", "term", term, "candidate", candidate, "lastIndex", 0, "lastTerm", 0, "trial", 0));
    }
    private void electionSafety() throws Exception {
        for (int i = 0; i < 3; i++) stop(i);
        Path safety = root.resolve("vote-safety"); LogStore.initialize(safety);
        TestKit.run("mỗi nhiệm kỳ chỉ bỏ một phiếu, kể cả khởi động lại", () -> {
            try (ReplicaNode node = new ReplicaNode(1, fixture.config(), fixture.serverTls(), new LogStore(safety), e -> new Message("OK"))) {
                node.start(m -> new Message("OK"), () -> { }, () -> { });
                TestKit.equal("1", vote(10, 2).get("granted"), "phiếu đầu");
                TestKit.equal("0", vote(10, 3).get("granted"), "không bỏ phiếu hai lần");
            }
            try (ReplicaNode node = new ReplicaNode(1, fixture.config(), fixture.serverTls(), new LogStore(safety), e -> new Message("OK"))) {
                node.start(m -> new Message("OK"), () -> { }, () -> { });
                TestKit.equal("0", vote(10, 3).get("granted"), "phiếu đã bền vững");
                TestKit.equal("1", vote(11, 3).get("granted"), "nhiệm kỳ mới được bỏ phiếu");
                LogEntry stale = LogEntry.create(1, 9, 1, "TEST", Map.of("op", "stale"), LogEntry.GENESIS);
                TestKit.equal("0", rpc(append(9, 0, 0, stale)).get("ok"), "APPEND nhiệm kỳ cũ bị từ chối");
                TestKit.equal(0L, node.status().lastIndex(), "APPEND cũ không sửa log");
                LogEntry first = LogEntry.create(1, 12, 1, "TEST", Map.of("op", "first"), LogEntry.GENESIS);
                LogEntry tail = LogEntry.create(2, 12, 2, "TEST", Map.of("op", "tail"), first.hash());
                LogEntry extra = LogEntry.create(3, 12, 3, "TEST", Map.of("op", "extra"), tail.hash());
                TestKit.equal("1", rpc(append(12, 0, 0, first, tail, extra)).get("ok"), "nạp đuôi chưa xác nhận");
                TestKit.equal("0", rpc(Message.of("VOTE", "term", 13, "candidate", 2, "lastIndex", 100, "lastTerm", 11, "trial", 0)).get("granted"), "từ chối nhật ký dài nhưng nhiệm kỳ cũ");
                TestKit.equal("0", rpc(Message.of("VOTE", "term", 13, "candidate", 2, "lastIndex", 2, "lastTerm", 12, "trial", 0)).get("granted"), "từ chối cùng nhiệm kỳ nhưng thiếu dòng");
                LogEntry replacement = LogEntry.create(2, 13, 4, "TEST", Map.of("op", "replacement"), first.hash());
                TestKit.equal("1", rpc(append(13, 1, 12, replacement)).get("ok"), "nhận đuôi mới");
                TestKit.equal(2L, node.status().lastIndex(), "cắt toàn bộ đuôi xung đột");
                TestKit.equal(replacement.hash(), vn.nhom05.auction.tools.VerifyLog.read(safety).getLast().hash(), "nội dung đuôi mới trên file");
            }
        });
        TestKit.run("server trống không có quyền bỏ phiếu", () -> {
            try (ReplicaNode node = new ReplicaNode(1, fixture.config(), fixture.serverTls(), new LogStore(root.resolve("learner")), e -> new Message("OK"))) {
                node.start(m -> new Message("OK"), () -> { }, () -> { });
                TestKit.equal("0", vote(10, 2).get("granted"), "từ chối bỏ phiếu");
                Message reply = rpc(Message.of("APPEND", "term", 10, "primary", 2, "prev", 0, "prevTerm", 0,
                        "commit", 0, "commitTerm", 10, "time", System.currentTimeMillis()));
                TestKit.equal("1", reply.get("ok"), "nhận heartbeat rỗng");
                TestKit.check(!node.status().voter(), "heartbeat rỗng chưa đủ phục hồi quyền bỏ phiếu");
            }
        });
    }
    private static Message append(long term, long previous, long previousTerm, LogEntry... entries) {
        Message m = Message.of("APPEND", "term", term, "primary", 2, "prev", previous, "prevTerm", previousTerm,
                "commit", 0, "commitTerm", 0, "time", System.currentTimeMillis());
        for (LogEntry e : entries) m.rows.add(Map.of("e", e.line()));
        return m;
    }

    /** Peer điều khiển được ACK, để tạo cửa sổ Raft hiếm mà test ngẫu nhiên khó chạm tới. */
    private final class ControlledPeer implements AutoCloseable {
        private final SSLServerSocket listener;
        private final Set<SSLSocket> sockets = ConcurrentHashMap.newKeySet();
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final List<LogEntry> log = new ArrayList<>();
        final CountDownLatch oldAck = new CountDownLatch(1), forwardArrived = new CountDownLatch(1);
        final AtomicBoolean allowCurrent = new AtomicBoolean();
        final AtomicInteger rejections = new AtomicInteger();
        final CountDownLatch rejection = new CountDownLatch(1);
        volatile boolean rejectAppends;
        final Queue<Throwable> failures = new ConcurrentLinkedQueue<>();
        volatile boolean closed;
        ControlledPeer() throws Exception {
            listener = fixture.serverTls().listen(fixture.config().nodes.get(2).peerAddress(), true);
            executor.submit(() -> {
                while (!closed) try {
                    SSLSocket s = (SSLSocket) listener.accept(); sockets.add(s);
                    executor.submit(() -> serve(s));
                } catch (IOException e) { if (!closed) failures.add(e); }
            });
        }
        private void serve(SSLSocket s) {
            try (s) {
                s.setSoLinger(true, 0); s.setSoTimeout(10000); s.startHandshake();
                DataInputStream in = new DataInputStream(s.getInputStream());
                while (!closed) {
                    Message request = Message.read(in, Message.MAX);
                    if (request.type.equals("FORWARD") || request.type.equals("SYNC")) {
                        forwardArrived.countDown();
                        // Chờ phía gọi hủy socket, giả lập chủ cũ treo khi xử lý lệnh.
                        in.read(); return;
                    }
                    Message reply = answer(request);
                    Thread.sleep(15); reply.write(s.getOutputStream());
                }
            } catch (EOFException | java.net.SocketException ignored) { }
            catch (Throwable e) { if (!closed) { failures.add(e); oldAck.countDown(); } }
            finally { sockets.remove(s); }
        }
        private synchronized Message answer(Message request) throws Exception {
            if (request.type.equals("VOTE")) return Message.of("REPLY", "term", request.num("term") - (request.get("trial").equals("1") ? 1 : 0), "granted", 1);
            if (!request.type.equals("APPEND")) return Message.error("RETRY", "thử");
            if (rejectAppends) { rejections.incrementAndGet(); rejection.countDown(); return Message.error("REJECTED", "lỗi mô phỏng"); }
            int bytes = request.encode().length;
            TestKit.check(request.rows.size() <= 500, "lô không quá 500 dòng");
            TestKit.check(bytes <= 1024 * 1024 || request.rows.size() == 1, "lô nhiều dòng không quá 1 MB");
            long previous = request.num("prev");
            boolean ok = previous <= log.size() && (previous == 0 || log.get((int) previous - 1).term() == request.num("prevTerm"));
            List<LogEntry> incoming = new ArrayList<>();
            for (Map<String, String> row : request.rows) incoming.add(LogEntry.parse(row.get("e")));
            if (!allowCurrent.get() && incoming.stream().anyMatch(e -> e.term() == request.num("term"))) ok = false;
            if (ok) {
                for (LogEntry e : incoming) {
                    if (e.index() <= log.size()) log.subList((int) e.index() - 1, log.size()).clear();
                    TestKit.equal((long) log.size() + 1, e.index(), "thứ tự bản sao điều khiển"); log.add(e);
                }
                if (!incoming.isEmpty()) oldAck.countDown();
            }
            return Message.of("REPLY", "term", request.num("term"), "ok", ok ? 1 : 0, "last", log.size());
        }
        @Override public void close() throws Exception {
            closed = true; listener.close();
            for (SSLSocket s : sockets) s.close();
            executor.shutdownNow(); TestKit.check(executor.awaitTermination(5, TimeUnit.SECONDS), "peer thử đã dừng");
        }
    }

    private void currentTermAndIsolation() throws Exception {
        for (int i = 0; i < 3; i++) stop(i);
        Path dir = root.resolve("old-term"); LogStore.initialize(dir);
        try (LogStore store = new LogStore(dir)) {
            for (int i = 1; i <= 3; i++) store.append(LogEntry.create(i, 1, i, "PRIMARY",
                    Map.of("server", "1", "pad", "x".repeat(i == 1 ? 1100000 : 450000)), store.lastHash()));
            store.force(); store.saveVote(1, 1, true);
        }
        ControlledPeer peer = new ControlledPeer();
        try (AuctionServer server = new AuctionServer(1, fixture.config(), dir)) {
            TestKit.run("đa số dòng nhiệm kỳ cũ chưa đủ commit; lô theo byte", () -> {
                TestKit.check(peer.oldAck.await(15, TimeUnit.SECONDS), "đã có ACK cho dòng cũ");
                Thread.sleep(300);
                TestKit.check(peer.failures.isEmpty(), "lỗi peer: " + peer.failures.peek());
                TestKit.equal(0L, server.node().status().commitIndex(), "không đếm đa số dòng nhiệm kỳ cũ");
                TestKit.check(!server.node().isPrimary(), "chưa sẵn sàng khi dòng nhiệm kỳ mới chưa commit");
                peer.allowCurrent.set(true);
                TestKit.await("commit dòng nhiệm kỳ mới kéo theo dòng cũ", 10000, server.node()::isPrimary);
                TestKit.check(server.node().status().commitIndex() >= 4, "đã commit cả tiền tố");
            });
            try (AuctionClient client = new AuctionClient(fixture.config(), fixture.clientTls(), 1, null)) {
                client.start();
                TestKit.await("client đăng nhập sau seed", 10000, () -> {
                    try { client.login("admin", "test-admin-123"); return true; } catch (Exception e) { return false; }
                });
                TestKit.run("từ chối APPEND phải nghỉ một giây dù có lệnh mới", () -> {
                    peer.rejectAppends = true;
                    CompletableFuture<Message> first = server.node().submit("PRIMARY", Map.of("server", "1"));
                    TestKit.check(peer.rejection.await(5, TimeUnit.SECONDS), "peer đã từ chối");
                    Thread.sleep(150);
                    CompletableFuture<Message> second = server.node().submit("PRIMARY", Map.of("server", "1"));
                    Thread.sleep(650);
                    TestKit.equal(1, peer.rejections.get(), "không gửi lặp trước một giây");
                    peer.rejectAppends = false; first.get(5, TimeUnit.SECONDS); second.get(5, TimeUnit.SECONDS);
                });
                TestKit.run("cô lập chủ không xác nhận và client không nhận OK", () -> {
                    peer.close();
                    CompletableFuture<Message> pending = server.node().submit("PRIMARY", Map.of("server", "1"));
                    AuctionClient.ServerException error = TestKit.expect(AuctionClient.ServerException.class, () -> client.request(Message.of("CREATE",
                            "name", "Không được OK", "desc", "", "startPrice", 1, "step", 1, "durationSec", 60, "delaySec", 0, "op", UUID.randomUUID())));
                    TestKit.equal("RETRY", error.code, "client nhận RETRY khi thiếu đa số");
                    TestKit.expect(ExecutionException.class, () -> pending.get(8, TimeUnit.SECONDS));
                    TestKit.check(!server.node().isPrimary(), "chủ bị cô lập thôi làm chủ");
                });
            }
        } finally { peer.close(); }
    }
    private void forwardCancellation() throws Exception {
        for (int i = 0; i < 3; i++) stop(i);
        TestKit.run("đổi chủ hủy ngay FORWARD chờ chủ cũ", () -> {
            try (ControlledPeer peer = new ControlledPeer();
                 ReplicaNode node = new ReplicaNode(1, fixture.config(), fixture.serverTls(), new LogStore(root.resolve("forward")), e -> new Message("OK"))) {
                node.start(m -> new Message("OK"), () -> { }, () -> { });
                rpc(append(10, 0, 0));
                CompletableFuture<Message> call = CompletableFuture.supplyAsync(() -> {
                    try { return node.forward(new Message("FORWARD"), 8000); }
                    catch (ReplicaNode.RetryException e) { throw new CompletionException(e); }
                });
                TestKit.check(peer.forwardArrived.await(5, TimeUnit.SECONDS), "FORWARD đã đến chủ cũ");
                long start = System.nanoTime();
                rpc(append(11, 0, 0).put("primary", 3));
                ExecutionException error = TestKit.expect(ExecutionException.class, () -> call.get(1500, TimeUnit.MILLISECONDS));
                TestKit.check(error.getCause() instanceof ReplicaNode.RetryException, "trả RETRY cho client");
                TestKit.check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500, "không chờ timeout 8 giây");
            }
        });
        TestKit.run("đổi chủ hủy cả SYNC đang chờ chủ cũ", () -> {
            try (ControlledPeer peer = new ControlledPeer();
                 ReplicaNode node = new ReplicaNode(1, fixture.config(), fixture.serverTls(), new LogStore(root.resolve("sync")), e -> new Message("OK"))) {
                node.start(m -> new Message("OK"), () -> { }, () -> { });
                rpc(append(10, 0, 0));
                CompletableFuture<Boolean> call = CompletableFuture.supplyAsync(() -> node.awaitCaughtUp(8000));
                TestKit.check(peer.forwardArrived.await(5, TimeUnit.SECONDS), "SYNC đã đến chủ cũ");
                long start = System.nanoTime();
                rpc(append(11, 0, 0).put("primary", 3));
                TestKit.equal(false, call.get(1500, TimeUnit.MILLISECONDS), "SYNC trả về chưa bắt kịp khi đổi chủ");
                TestKit.check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500, "SYNC không chờ hạn 8 giây");
            }
        });
        TestKit.run("hạn bắt tay nội bộ ngắn, không đổi hạn client", () -> {
            try (java.net.ServerSocket blackhole = new java.net.ServerSocket(7322)) {
                long start = System.nanoTime();
                TestKit.expect(java.net.SocketTimeoutException.class, () -> fixture.serverTls().connectPeer(new java.net.InetSocketAddress("127.0.0.1", 7322), 1000));
                TestKit.check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2000, "bắt tay nội bộ không chờ 5 giây");
            }
        });
        TestKit.run("server phụ force trước khi trả APPEND OK", () -> {
            try (LogStore store = new LogStore(root.resolve("ack-force"))) {
                TestKit.ForceChannel channel = TestKit.recordForces(store);
                try (ReplicaNode node = new ReplicaNode(1, fixture.config(), fixture.serverTls(), store, e -> new Message("OK"))) {
                    node.start(m -> new Message("OK"), () -> { }, () -> { });
                    LogEntry entry = LogEntry.create(1, 1, 1, "TEST", Map.of("op", "force"), LogEntry.GENESIS);
                    TestKit.equal("1", rpc(append(1, 0, 0, entry)).get("ok"), "server phụ đã chép");
                    TestKit.check(channel.forces > 0, "ACK chỉ đến sau force thật");
                }
            }
        });
    }
    private void higherTermPreVote() throws Exception {
        for (int i = 0; i < 3; i++) stop(i);
        Path a = root.resolve("h2-long"), b = root.resolve("h2-short");
        for (Path dir : List.of(a, b)) {
            LogStore.initialize(dir);
            try (LogStore store = new LogStore(dir)) {
                int count = dir.equals(a) ? 3 : 2;
                for (int i = 1; i <= count; i++) store.append(LogEntry.create(i, 1, i, "PRIMARY", Map.of("server", "1"), store.lastHash()));
                store.force(); store.saveVote(dir.equals(a) ? 1 : 2, dir.equals(a) ? 1 : 3, true);
            }
        }
        TestKit.run("hỏi thử học nhiệm kỳ cao, hai node thoát kẹt bầu chọn", () -> {
            try (ReplicaNode longLog = new ReplicaNode(1, fixture.config(), fixture.serverTls(), new LogStore(a), e -> new Message("OK"));
                 ReplicaNode shortLog = new ReplicaNode(2, fixture.config(), fixture.serverTls(), new LogStore(b), e -> new Message("OK"))) {
                longLog.start(m -> new Message("OK"), () -> { }, () -> { });
                shortLog.start(m -> new Message("OK"), () -> { }, () -> { });
                TestKit.await("node nhật ký dài làm chủ", 15000, longLog::isPrimary);
                TestKit.check(longLog.status().term() >= 3, "đã học nhiệm kỳ 2 và bầu ở nhiệm kỳ sau");
            }
        });
    }
    private static void applierCrash() throws Exception {
        Path root = TestKit.tempDir("applier-crash");
        TestKit.Fixture f = TestKit.fixture(root.resolve("config"), 7221, 7321);
        // IP loopback riêng tránh TIME_WAIT của các socket vừa đóng trong tiến trình cha trên Windows.
        Config config = Config.of(f.config().dir, List.of(new Config.Node(1, "127.0.0.2", 7221, 7321)), Map.of());
        LogStore.initialize(root.resolve("data"));
        try (ReplicaNode node = new ReplicaNode(1, config, f.serverTls(), new LogStore(root.resolve("data")), e -> { throw new IllegalStateException("lỗi mô phỏng"); })) {
            node.start(m -> new Message("OK"), () -> { }, () -> { });
            TestKit.await("chủ một node", 10000, node::isPrimary);
            node.submit("TEST", Map.of("op", "crash")).get(5, TimeUnit.SECONDS);
            throw new AssertionError("applier lỗi nhưng tiến trình vẫn chạy");
        }
    }
    private void applierFailureTest() throws Exception {
        for (int i = 0; i < 3; i++) stop(i);
        TestKit.run("applier lỗi thì dừng tiến trình, ghi rõ dòng và loại lỗi", () -> {
            String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
            if (!Files.exists(Path.of(java))) java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Path output = root.resolve("applier-crash.txt");
            Process p = new ProcessBuilder(java, "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", System.getProperty("java.class.path"), ClusterTest.class.getName(), "applier-crash")
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            try {
                TestKit.check(p.waitFor(25, TimeUnit.SECONDS), "tiến trình phải dừng khi áp dụng lỗi");
                TestKit.equal(3, p.exitValue(), "mã thoát khi applier lỗi");
                String text = Files.readString(output);
                TestKit.check(text.contains("LỖI ÁP DỤNG dòng 2") && text.contains("IllegalStateException"), "log chỉ rõ dòng và loại ngoại lệ");
            } finally { if (p.isAlive()) { p.destroyForcibly(); p.waitFor(5, TimeUnit.SECONDS); } }
        });
    }
    private void scenario() throws Exception {
        TestKit.run("bầu một chủ và nhân bản", () -> {
            waitPrimary(); submit("before-failover");
            TestKit.await("ba bản sao", 10000, () -> applied.stream().allMatch(a -> a.contains("before-failover")));
        });
        int old = primary();
        TestKit.run("đổi chủ giữ lượt đã xác nhận", () -> {
            stop(old); int p = waitPrimary();
            TestKit.check(applied.get(p).contains("before-failover"), "chủ mới giữ lệnh OK"); submit("after-failover");
            applied.get(old).clear(); start(old);
            TestKit.await("server trở lại bắt kịp", 12000, () -> applied.get(old).contains("after-failover"));
        });
        TestKit.run("một phần ba không xác nhận ghi", () -> {
            int p = primary(); int a = (p + 1) % 3, b = (p + 2) % 3; stop(a); stop(b);
            CompletableFuture<Message> f = nodes[p].submit("TEST", Map.of("op", "minority"));
            TestKit.expect(ExecutionException.class, () -> f.get(8, TimeUnit.SECONDS));
            TestKit.check(!nodes[p].isPrimary(), "thiểu số thôi làm chủ");
            applied.get(a).clear(); applied.get(b).clear(); start(a); start(b); waitPrimary(); submit("restored");
        });
        TestKit.run("mất dữ liệu chép lại rồi mới bỏ phiếu", () -> {
            int victim = (primary() + 1) % 3; stop(victim);
            Files.delete(data(victim).resolve("auction.log")); Files.delete(data(victim).resolve("vote.properties"));
            try (LogStore empty = new LogStore(data(victim))) {
                try (ReplicaNode probe = new ReplicaNode(victim + 1, fixture.config(), fixture.serverTls(), empty, e -> new Message("OK"))) {
                    TestKit.check(!probe.status().voter(), "server mất dữ liệu không có phiếu");
                }
            }
            applied.get(victim).clear(); start(victim);
            TestKit.await("phục hồi quyền bỏ phiếu sau khi chép", 15000, () -> nodes[victim].status().voter());
            TestKit.await("dữ liệu đã phục hồi", 10000, () -> applied.get(victim).contains("restored"));
        });
        TestKit.run("cổng nội bộ bắt buộc khóa cụm", () -> {
            TestKit.expect(IOException.class, () -> {
                try (SSLSocket s = fixture.clientTls().connect(fixture.config().nodes.get(1).peerAddress(), 2000)) {
                    Message.of("VOTE", "term", 999).write(s.getOutputStream());
                    Message.read(new DataInputStream(s.getInputStream()), Message.MAX);
                }
            });
        });
        TestKit.run("ba nhật ký giống hệt nhau", () -> {
            submit("last"); TestKit.await("đồng nhất nhật ký", 12000, () -> lines(0).equals(lines(1)) && lines(1).equals(lines(2)));
            TestKit.await("áp dụng cuối", 10000, () -> applied.stream().allMatch(a -> a.contains("last")));
        });
    }
    private void primaryForceSafety() throws Exception {
        TestKit.run("chủ chưa force xong không commit dù cả hai phụ đã ACK", () -> {
            int p = waitPrimary();
            submit("before-primary-force");
            TestKit.await("cụm ổn định trước khi chặn đĩa chủ", 10000,
                    () -> applied.stream().allMatch(list -> list.contains("before-primary-force")));
            TestKit.ForceChannel channel = TestKit.recordForces(nodes[p]);
            TestKit.ForceGate gate = channel.blockNextForce();
            long before = nodes[p].status().commitIndex();
            CompletableFuture<Message> result = null;
            try {
                result = nodes[p].submit("TEST", Map.of("op", "blocked-primary-force"));
                TestKit.await("cả hai phụ đã ACK về tới chủ", 10000, () -> {
                    List<ReplicaNode.PeerStatus> peers = nodes[p].status().peers();
                    return peers.size() == 2 && peers.stream().allMatch(peer -> peer.lag() == 0);
                });
                TestKit.equal(before, nodes[p].status().commitIndex(), "Server chủ chưa force xong không được commit");
                TestKit.check(!result.isDone(), "Server chủ chưa force xong không được trả OK");
                TestKit.check(gate.entered.await(1, TimeUnit.SECONDS), "Server chủ phải gọi force thật");
                TestKit.equal(0, channel.forces, "force của chủ vẫn đang bị chặn");
            } finally { gate.release.countDown(); }
            TestKit.equal("OK", result.get(8, TimeUnit.SECONDS).type, "bỏ chặn force thì mới trả OK");
            TestKit.check(channel.forces > 0, "force thật đã hoàn tất trước OK");
        });
    }
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("applier-crash")) { applierCrash(); return; }
        ClusterTest test = new ClusterTest(args.length == 0 || args[0].equals("leader-force"));
        try {
            if (args.length == 0) { test.scenario(); test.primaryForceSafety(); test.electionSafety(); test.currentTermAndIsolation(); test.forwardCancellation(); test.higherTermPreVote(); test.applierFailureTest(); }
            else if (args[0].equals("protocol")) test.electionSafety();
            else if (args[0].equals("current-term")) test.currentTermAndIsolation();
            else if (args[0].equals("h2")) test.higherTermPreVote();
            else if (args[0].equals("leader-force")) test.primaryForceSafety();
            else throw new IllegalArgumentException("Chế độ test không hợp lệ");
        } finally { for (int i = 0; i < 3; i++) test.stop(i); }
    }
}
