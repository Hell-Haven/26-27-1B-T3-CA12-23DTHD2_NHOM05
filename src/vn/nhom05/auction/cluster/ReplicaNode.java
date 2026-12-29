package vn.nhom05.auction.cluster;

import vn.nhom05.auction.common.*;
import javax.net.ssl.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/**
 * Đồng bộ theo mô hình Primary – Backup, dựa trên thuật toán Raft.
 *
 *  - Mỗi nhiệm kỳ (term) có tối đa một Server chủ, do đa số server bầu ra.
 *  - Chỉ Server chủ được thêm dòng vào nhật ký; các Server phụ chép lại y nguyên.
 *  - Một dòng được XÁC NHẬN khi đã nằm trên đĩa của Server chủ và của đa số server (2/3).
 *  - Server chỉ bỏ phiếu cho ứng viên có nhật ký không cũ hơn mình. Vì hai nhóm đa số luôn có
 *    chung ít nhất một server, Server chủ mới chắc chắn có mọi dòng đã xác nhận.
 */
public final class ReplicaNode implements Closeable {
    public enum Role { PRIMARY, BACKUP, CANDIDATE }

    /** Server này không phải Server chủ, hoặc chưa chắc lệnh đã được xác nhận: client nên gửi lại với cùng mã lệnh. */
    public static final class RetryException extends Exception {
        public RetryException(String message) { super(message); }
    }

    /** Trạng thái để hiển thị trên màn hình giám sát. */
    public record PeerStatus(int id, boolean online, long lag, double latencyMs) { }
    public record Status(int id, Role role, long term, int primary, long lastIndex, long commitIndex, boolean voter, List<PeerStatus> peers) { }

    private static final int HEARTBEAT_MS = 300;
    private static final int ELECTION_MIN_MS = 1500, ELECTION_MAX_MS = 3000;
    private static final int QUORUM_LOST_MS = 2500;
    private static final int RPC_TIMEOUT_MS = 1000;
    private static final int BATCH = 500;
    private static final int BATCH_BYTES = 1024 * 1024;

    private static final class Peer {
        final Config.Node node; final PeerLink link;
        long next = 1, match, lastContact, nextHeartbeat;
        double latencyMs = -1;
        Peer(Config.Node node, PeerLink link) { this.node = node; this.link = link; }
    }
    private record Pending(long term, CompletableFuture<Message> result) { }

    public final int id;
    private final LogStore store;
    private final Function<LogEntry, Message> applier;
    private final Map<Integer, Peer> peers = new TreeMap<>();
    private final int majority;
    private final SSLServerSocket listener;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "peer"); t.setDaemon(true); return t; });
    private final Set<SSLSocket> inbound = ConcurrentHashMap.newKeySet();

    // Mọi biến dưới đây được bảo vệ bởi synchronized(this).
    private Role role = Role.BACKUP;
    private int primary;                    // 0 = chưa biết
    private long commitIndex, lastApplied, durable, readyIndex;
    private boolean ready;                  // Server chủ đã áp dụng hết nhật ký cũ, được nhận lệnh
    private boolean caughtUp;
    private long firstCommit = -1;
    private long lastHeard = now() - ELECTION_MAX_MS; // lần cuối nhận Heartbeat của Server chủ
    private long electionAt = now() + randomTimeout();
    private long clockOffset;               // chênh lệch đồng hồ so với Server chủ
    private final Map<Long, Pending> pending = new HashMap<>();
    private volatile boolean closed;
    private final List<Thread> threads = new CopyOnWriteArrayList<>();

    private Function<Message, Message> forwardHandler = m -> Message.error("RETRY", "Server chưa sẵn sàng");
    private Runnable onReady = () -> { };
    private Runnable onRoleChange = () -> { };

    public ReplicaNode(int id, Config config, Tls tls, LogStore store, Function<LogEntry, Message> applier) throws IOException {
        this.id = id;
        this.store = store;
        this.applier = applier;
        config.nodes.values().stream().filter(n -> n.id() != id).forEach(n -> peers.put(n.id(), new Peer(n, new PeerLink(tls, n))));
        majority = config.nodes.size() / 2 + 1;
        listener = tls.listen(config.nodes.get(id).peerAddress(), true);
    }

    public void start(Function<Message, Message> forwardHandler, Runnable onReady, Runnable onRoleChange) {
        this.forwardHandler = forwardHandler;
        this.onReady = onReady;
        this.onRoleChange = onRoleChange;
        thread("accept", this::acceptLoop);
        thread("clock", this::electionLoop);
        thread("disk", this::flushLoop);
        thread("apply", this::applyLoop);
        for (Peer p : peers.values()) thread("replicate-" + p.node.id(), () -> replicateLoop(p));
    }

    // =============================== Dùng bởi phần đấu giá ===============================

    /** Ghi một lệnh vào nhật ký. Kết quả chỉ có khi lệnh đã được đa số server ghi xuống đĩa. */
    public synchronized CompletableFuture<Message> submit(String type, Map<String, String> fields) throws RetryException {
        if (closed || role != Role.PRIMARY || !ready) throw new RetryException("Đang chuyển Server chủ");
        CompletableFuture<Message> result = new CompletableFuture<>();
        pending.put(appendLocal(type, fields), new Pending(store.term, result));
        return result;
    }

    public synchronized boolean isPrimary() { return !closed && role == Role.PRIMARY && ready; }

    public synchronized boolean hasCaughtUp() { return caughtUp; }

    /** Hỏi mốc đã xác nhận của chủ rồi chờ sổ cục bộ áp dụng tới đó; không giữ khóa khi gọi mạng. */
    public boolean awaitCaughtUp(long timeoutMs) {
        long deadline = now() + timeoutMs;
        Peer peer;
        long term, epoch;
        synchronized (this) {
            if (isPrimary()) return true;
            if (closed || (peer = peers.get(primary)) == null) return false;
            term = store.term;
            epoch = peer.link.forwardEpoch();
        }
        Message reply;
        try { reply = peer.link.callForward(new Message("SYNC"), (int) Math.max(1, deadline - now()), epoch); }
        catch (IOException e) { return false; }
        if (reply.isError()) return false;
        long target = reply.num("commit");
        synchronized (this) {
            while (!closed && store.term == term && primary == peer.node.id() && reply.num("term") == term) {
                if (lastApplied >= target) { caughtUp = true; return true; }
                long remaining = deadline - now();
                if (remaining <= 0) return false;
                try { wait(remaining); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            return false;
        }
    }

    private synchronized Message onSync() {
        return isPrimary() ? Message.of("OK", "term", store.term, "commit", commitIndex)
                : Message.error("RETRY", "Server chủ chưa sẵn sàng");
    }

    /** Chuyển lệnh của client sang Server chủ. */
    public Message forward(Message request, int timeoutMs) throws RetryException {
        Peer p;
        long epoch;
        synchronized (this) { p = peers.get(primary); epoch = p == null ? 0 : p.link.forwardEpoch(); }
        if (p == null) throw new RetryException("Chưa có Server chủ");
        try { return p.link.callForward(request, timeoutMs, epoch); }
        catch (IOException e) { throw new RetryException("Mất liên lạc với Server chủ"); }
    }

    /** Giờ chung của cụm: Server phụ bù chênh lệch với đồng hồ Server chủ, và giờ không bao giờ chạy lùi. */
    public synchronized long clusterTime() { return Math.max(System.currentTimeMillis() + clockOffset, store.lastTs()); }

    public synchronized Status status() {
        List<PeerStatus> list = new ArrayList<>();
        if (role == Role.PRIMARY)
            for (Peer p : peers.values())
                list.add(new PeerStatus(p.node.id(), now() - p.lastContact < QUORUM_LOST_MS && p.latencyMs >= 0, store.lastIndex() - p.match, p.latencyMs));
        return new Status(id, role, store.term, primary, store.lastIndex(), commitIndex, store.voter, list);
    }

    // =============================== Server chủ: ghi và nhân bản ===============================

    private long appendLocal(String type, Map<String, String> fields) {
        LogEntry e = LogEntry.create(store.lastIndex() + 1, store.term, clusterTime(), type, fields, store.lastHash());
        try { store.append(e); } catch (IOException x) { throw diskFailure(x); }
        notifyAll(); // đánh thức luồng ghi đĩa và các luồng nhân bản, hai việc chạy song song
        return e.index();
    }

    /** Ép nhật ký của Server chủ xuống đĩa. Nhiều lượt đặt giá đến cùng lúc dùng chung một lần ghi. */
    private void flushLoop() {
        while (!closed) {
            long target, term;
            synchronized (this) {
                while (!closed && (role != Role.PRIMARY || durable >= store.lastIndex())) waitFor(1000);
                if (closed) return;
                target = store.lastIndex(); term = store.term;
            }
            try { store.force(); } catch (IOException e) { throw diskFailure(e); }
            synchronized (this) {
                if (role == Role.PRIMARY && store.term == term) { durable = Math.max(durable, target); advanceCommit(); }
            }
        }
    }

    private void replicateLoop(Peer p) {
        while (!closed) {
            Message request = new Message("APPEND");
            long term, previous, sentAt;
            synchronized (this) {
                while (!closed && (role != Role.PRIMARY || (p.next > store.lastIndex() && now() < p.nextHeartbeat)))
                    waitFor(role == Role.PRIMARY ? Math.max(1, p.nextHeartbeat - now()) : 1000);
                if (closed) return;
                term = store.term;
                previous = p.next - 1;
                request.put("term", term).put("primary", id).put("prev", previous).put("prevTerm", store.termAt(previous))
                        .put("commit", commitIndex).put("commitTerm", store.termAt(commitIndex)).put("time", clusterTime());
                int bytes = request.encode().length;
                for (long i = p.next; i <= store.lastIndex() && request.rows.size() < BATCH; i++) {
                    String line = store.get(i).line();
                    int size = Message.escape(line).getBytes(StandardCharsets.UTF_8).length + 5;
                    if (!request.rows.isEmpty() && bytes + size > BATCH_BYTES) break;
                    request.rows.add(Map.of("e", line));
                    bytes += size;
                }
                p.nextHeartbeat = now() + HEARTBEAT_MS;
            }
            sentAt = System.nanoTime();
            Message reply;
            try { reply = p.link.call(request, RPC_TIMEOUT_MS); }
            catch (IOException e) { pause(200); continue; }
            double ms = (System.nanoTime() - sentAt) / 1e6;
            synchronized (this) {
                if (reply.isError()) {
                    log("Server " + p.node.id() + " từ chối nhật ký: " + reply.get("text"));
                    long retryAt = now() + 1000;
                    // wait nhả khóa node; notify từ lệnh mới không được làm mất khoảng nghỉ này.
                    while (!closed && role == Role.PRIMARY && store.term == term && now() < retryAt) waitFor(Math.max(1, retryAt - now()));
                    continue;
                }
                if (reply.num("term") > store.term) { becomeBackup(reply.num("term"), 0); continue; }
                if (role != Role.PRIMARY || store.term != term) continue;
                p.lastContact = now();
                p.latencyMs = p.latencyMs < 0 ? ms : p.latencyMs * 0.8 + ms * 0.2;
                if (reply.get("ok").equals("1")) {
                    p.match = Math.max(p.match, previous + request.rows.size());
                    p.next = p.match + 1;
                    advanceCommit();
                } else p.next = Math.max(1, Math.min(previous, reply.num("last") + 1)); // lùi lại tới chỗ hai nhật ký giống nhau
            }
        }
    }

    /** Xác nhận dòng mới nhất mà Server chủ và đa số server đã có trên đĩa. */
    private void advanceCommit() {
        for (long n = Math.min(durable, store.lastIndex()); n > commitIndex; n--) {
            if (store.termAt(n) != store.term) return; // chỉ đếm bản sao cho dòng của nhiệm kỳ hiện tại (luật an toàn của Raft)
            long index = n;
            if (1 + peers.values().stream().filter(p -> p.match >= index).count() >= majority) {
                commitIndex = n;
                peers.values().forEach(p -> p.nextHeartbeat = Long.MIN_VALUE); // báo ngay cho Server phụ để client bên đó thấy giá mới
                notifyAll();
                return;
            }
        }
    }

    /** Áp dụng các dòng đã xác nhận, đúng thứ tự, trên MỌI server: cùng nhật ký thì cùng kết quả. */
    private void applyLoop() {
        while (!closed) {
            LogEntry e;
            synchronized (this) {
                while (!closed && lastApplied >= commitIndex) waitFor(1000);
                if (closed) return;
                e = store.get(lastApplied + 1);
            }
            Message result;
            try { result = e.type().equals("PRIMARY") ? null : applier.apply(e); }
            catch (Throwable failure) {
                System.err.println("[Server " + id + "] LỖI ÁP DỤNG dòng " + e.index() + ", loại " + e.type()
                        + ", ngoại lệ " + failure.getClass().getSimpleName() + "; dừng server để server khác tiếp quản");
                Runtime.getRuntime().halt(3);
                return;
            }
            boolean becameReady = false;
            Pending waiting;
            synchronized (this) {
                lastApplied = e.index();
                if (firstCommit >= 0 && lastApplied >= firstCommit) caughtUp = true;
                waiting = pending.remove(e.index());
                if (!closed && role == Role.PRIMARY && !ready && lastApplied >= readyIndex) { ready = true; caughtUp = true; becameReady = true; }
                notifyAll();
            }
            if (waiting != null) {
                if (waiting.term == e.term()) waiting.result.complete(result);
                else waiting.result.completeExceptionally(new RetryException("Đã đổi Server chủ"));
            }
            if (becameReady) pool.execute(onReady);
        }
    }

    // =============================== Server phụ: chép nhật ký ===============================

    private synchronized Message onAppend(Message m) throws IOException {
        if (closed) throw new IOException("Server đang dừng");
        long term = m.num("term"), previous = m.num("prev");
        if (term < store.term) return Message.of("REPLY", "ok", 0, "term", store.term, "last", store.lastIndex());
        if (term > store.term || role != Role.BACKUP || primary != m.num("primary")) becomeBackup(term, (int) m.num("primary"));
        lastHeard = now();
        electionAt = now() + randomTimeout();
        clockOffset = m.num("time") - System.currentTimeMillis();

        if (previous > store.lastIndex() || store.termAt(previous) != m.num("prevTerm"))
            return Message.of("REPLY", "ok", 0, "term", store.term, "last", Math.min(store.lastIndex(), previous - 1));

        for (Map<String, String> row : m.rows) {
            LogEntry e = LogEntry.parse(row.get("e"));
            if (e.index() <= store.lastIndex()) {
                if (store.termAt(e.index()) == e.term()) {
                    if (!store.get(e.index()).hash().equals(e.hash())) throw new IOException("Cùng nhiệm kỳ nhưng khác nội dung ở dòng " + e.index());
                    continue;
                }
                if (e.index() <= commitIndex) throw new IOException("Server chủ muốn sửa dòng đã xác nhận " + e.index());
                store.truncateFrom(e.index());
            }
            store.append(e);
        }
        store.force(); // phải nằm trên đĩa rồi mới trả lời "đã chép"
        long known = previous + m.rows.size();
        if (firstCommit < 0 && m.num("commit") > 0) firstCommit = m.num("commit");
        if (Math.min(m.num("commit"), known) > commitIndex) { commitIndex = Math.min(m.num("commit"), known); notifyAll(); }
        if (!store.voter && m.num("commit") > 0 && m.num("commitTerm") == term && known >= m.num("commit")
                && store.termAt(m.num("commit")) == term) {
            // Giới hạn: mất đĩa đồng thời với chia cắt mạng có thể làm mất nhiệm kỳ đã bỏ phiếu trước đó.
            // Cụm này phục hồi theo chủ hiện tại, chưa có cơ chế thay thành viên/fencing cho tình huống đó.
            store.saveVote(store.term, primary, true);
            log("Đã chép xong dữ liệu, tham gia bỏ phiếu trở lại");
        }
        return Message.of("REPLY", "ok", 1, "term", store.term, "last", store.lastIndex());
    }

    // =============================== Heartbeat và bầu Server chủ ===============================

    private void electionLoop() {
        while (!closed) {
            pause(50);
            boolean elect;
            synchronized (this) {
                if (role == Role.PRIMARY) {
                    long alive = 1 + peers.values().stream().filter(p -> now() - p.lastContact < QUORUM_LOST_MS).count();
                    if (alive < majority) { log("Mất liên lạc với đa số server, thôi làm Server chủ"); becomeBackup(store.term, 0); }
                }
                elect = role != Role.PRIMARY && store.voter && now() >= electionAt;
                if (elect) {
                    Peer oldPrimary = peers.get(primary);
                    if (oldPrimary != null) oldPrimary.link.cancelForwards();
                    primary = 0;
                }
            }
            if (elect) try { runElection(); } catch (IOException e) { throw diskFailure(e); }
        }
    }

    private void runElection() throws IOException {
        Message ask;
        // Vòng hỏi thử: không tăng nhiệm kỳ, để server vừa mất mạng quay lại không làm gián đoạn Server chủ đang chạy.
        synchronized (this) { ask = voteRequest(store.term + 1, true); }
        boolean likely = collectVotes(ask);
        synchronized (this) {
            electionAt = now() + randomTimeout(); // ngẫu nhiên để các ứng viên không liên tục tranh nhau
            if (closed || !likely || role == Role.PRIMARY || primary != 0 || store.term + 1 != ask.num("term")) return;
            role = Role.CANDIDATE;
            store.saveVote(store.term + 1, id, true); // tự bỏ phiếu cho mình, ghi xuống đĩa trước
            ask = voteRequest(store.term, false);
            log("Ứng cử Server chủ, nhiệm kỳ " + store.term);
        }
        boolean won = collectVotes(ask);
        synchronized (this) {
            if (closed || !won || role != Role.CANDIDATE || store.term != ask.num("term")) return;
            role = Role.PRIMARY;
            primary = id;
            ready = false;
            for (Peer p : peers.values()) { p.next = store.lastIndex() + 1; p.match = 0; p.lastContact = now(); p.nextHeartbeat = Long.MIN_VALUE; p.latencyMs = -1; }
            store.force();
            durable = store.lastIndex();
            // Dòng mở đầu nhiệm kỳ: khi dòng này được xác nhận thì mọi dòng cũ cũng được xác nhận theo.
            readyIndex = appendLocal("PRIMARY", Map.of("server", String.valueOf(id)));
            log("TRỞ THÀNH SERVER CHỦ, nhiệm kỳ " + store.term);
        }
        onRoleChange.run();
    }

    private Message voteRequest(long term, boolean trial) {
        return Message.of("VOTE", "term", term, "candidate", id, "lastIndex", store.lastIndex(), "lastTerm", store.termAt(store.lastIndex()), "trial", trial ? 1 : 0);
    }

    private boolean collectVotes(Message ask) {
        CompletionService<Boolean> answers = new ExecutorCompletionService<>(pool);
        for (Peer p : peers.values()) answers.submit(() -> {
            Message reply = p.link.call(ask, 700);
            if (reply.isError()) return false;
            synchronized (this) {
                if (reply.num("term") > store.term && (!ask.get("trial").equals("1") || role != Role.PRIMARY))
                    becomeBackup(reply.num("term"), 0);
            }
            return reply.get("granted").equals("1");
        });
        int votes = 1;
        for (int i = 0; i < peers.size() && votes < majority; i++) {
            try { if (answers.take().get()) votes++; }
            catch (ExecutionException ignored) { /* server đó đang tắt */ }
            catch (InterruptedException e) { return false; }
        }
        return votes >= majority;
    }

    private synchronized Message onVote(Message m) throws IOException {
        if (closed) throw new IOException("Server đang dừng");
        long term = m.num("term"), lastTerm = store.termAt(store.lastIndex());
        boolean upToDate = m.num("lastTerm") > lastTerm || (m.num("lastTerm") == lastTerm && m.num("lastIndex") >= store.lastIndex());
        boolean granted;
        if (m.get("trial").equals("1")) {
            granted = store.voter && upToDate && term > store.term && role != Role.PRIMARY && now() - lastHeard > ELECTION_MIN_MS;
        } else {
            if (term > store.term) becomeBackup(term, 0);
            long candidate = m.num("candidate");
            granted = store.voter && upToDate && term == store.term && (store.votedFor == 0 || store.votedFor == candidate);
            if (granted) { store.saveVote(term, candidate, true); electionAt = now() + randomTimeout(); }
        }
        return Message.of("REPLY", "granted", granted ? 1 : 0, "term", store.term);
    }

    private void becomeBackup(long term, int newPrimary) {
        boolean changed = role == Role.PRIMARY || primary != newPrimary;
        if (primary != newPrimary) {
            Peer oldPrimary = peers.get(primary);
            if (oldPrimary != null) oldPrimary.link.cancelForwards();
        }
        try { if (term > store.term) store.saveVote(term, 0, store.voter); } catch (IOException e) { throw diskFailure(e); }
        role = Role.BACKUP;
        primary = newPrimary;
        ready = false;
        electionAt = now() + randomTimeout();
        // Chưa biết các lệnh này có được Server chủ mới giữ lại không: client sẽ hỏi lại bằng cùng mã lệnh.
        List<Pending> waiting = List.copyOf(pending.values());
        pending.clear();
        for (Pending p : waiting) pool.execute(() -> p.result.completeExceptionally(new RetryException("Đã đổi Server chủ")));
        notifyAll();
        if (changed) {
            if (newPrimary != 0) log("Đi theo Server chủ " + newPrimary + ", nhiệm kỳ " + store.term);
            pool.execute(onRoleChange);
        }
    }

    // =============================== Cổng nội bộ ===============================

    private void acceptLoop() {
        while (!closed) {
            try {
                SSLSocket s = (SSLSocket) listener.accept();
                pool.execute(() -> servePeer(s));
            } catch (IOException e) { if (!closed) pause(100); }
        }
    }

    private void servePeer(SSLSocket socket) {
        inbound.add(socket);
        try (socket) {
            if (closed) return;
            socket.setSoTimeout(1000);
            socket.setTcpNoDelay(true);
            socket.startHandshake(); // ai không có khóa của cụm sẽ bị loại ở đây
            socket.setSoTimeout(60_000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            while (!closed) {
                Message m = Message.read(in, Message.MAX), reply;
                try {
                    reply = switch (m.type) {
                        case "APPEND" -> onAppend(m);
                        case "VOTE" -> onVote(m);
                        case "FORWARD" -> forwardHandler.apply(m);
                        case "SYNC" -> onSync();
                        default -> Message.error("BAD_REQUEST", "Không hiểu gói " + m.type);
                    };
                } catch (IOException | IllegalArgumentException e) {
                    log("Lỗi khi xử lý " + m.type + ": " + e.getMessage());
                    reply = Message.error("REJECTED", String.valueOf(e.getMessage()));
                }
                reply.write(socket.getOutputStream());
            }
        } catch (IOException ignored) { /* bên kia đóng kết nối */ }
        finally { inbound.remove(socket); }
    }

    // =============================== Tiện ích ===============================

    private static long now() { return System.nanoTime() / 1_000_000; }
    private static long randomTimeout() { return ThreadLocalRandom.current().nextLong(ELECTION_MIN_MS, ELECTION_MAX_MS); }
    private void waitFor(long ms) { try { wait(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
    private static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
    private void log(String text) { System.out.printf("%tT [Server %d] %s%n", System.currentTimeMillis(), id, text); }

    private void thread(String name, Runnable body) {
        Thread t = new Thread(body, name + "@" + id);
        t.setDaemon(true);
        threads.add(t);
        t.start();
    }

    /** Không ghi được đĩa thì server không được phép tiếp tục xác nhận: dừng hẳn để Server phụ tiếp quản. */
    private RuntimeException diskFailure(IOException e) {
        if (!closed) {
            System.err.println("[Server " + id + "] LỖI Ổ ĐĨA, dừng server: " + e);
            Runtime.getRuntime().halt(2);
        }
        return new IllegalStateException(e);
    }

    @Override public void close() {
        closed = true;
        List<Pending> waiting;
        synchronized (this) {
            ready = false;
            waiting = List.copyOf(pending.values());
            pending.clear();
            notifyAll();
        }
        waiting.forEach(p -> p.result.completeExceptionally(new RetryException("Server đang dừng")));
        try { listener.close(); } catch (IOException ignored) { }
        inbound.forEach(s -> { try { s.close(); } catch (IOException ignored) { } });
        peers.values().forEach(p -> p.link.close());
        // Đợi luồng ghi đĩa dừng trước khi đóng file, tránh ghi vào kênh đã đóng.
        for (Thread t : threads) if (t != Thread.currentThread()) {
            try { t.join(6000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        pool.shutdown();
        synchronized (this) { try { store.close(); } catch (IOException ignored) { } }
    }
}
