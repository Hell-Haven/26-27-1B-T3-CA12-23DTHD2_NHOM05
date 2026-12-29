package vn.nhom05.auction.client;

import vn.nhom05.auction.common.*;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.*;

/** Một luồng đọc duy nhất phân phối phản hồi theo rid; luồng gọi không đọc socket. */
public final class AuctionClient implements AutoCloseable {
    public interface Listener {
        default void onMessage(Message push) {}
        default void onConnection(boolean online, Config.Node server) {}
    }
    public static final class ServerException extends Exception {
        public final String code;
        public final Message reply;
        public ServerException(Message reply) {
            super(reply.get("text")); this.reply = reply; code = reply.get("code");
        }
    }
    private final Tls tls;
    private final Listener listener;
    private final List<Config.Node> nodes;
    // JDK 21 ghim luồng ảo khi chờ trong synchronized; khóa này cho phép nhường luồng mang.
    private final ReentrantLock state = new ReentrantLock(), writeLock = new ReentrantLock(), identity = new ReentrantLock();
    private final Condition stateChanged = state.newCondition();
    private final Map<String, CompletableFuture<Message>> pending = new ConcurrentHashMap<>();
    private final Set<String> watches = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> versions = new ConcurrentHashMap<>();
    private final ReentrantLock delivery = new ReentrantLock();
    private final Set<String> notifications = new HashSet<>();
    private volatile boolean closed, started, online;
    private volatile SSLSocket socket;
    private volatile Config.Node server;
    private volatile String user = "", password = "", role = "";
    private Thread network;
    private volatile Thread restoring;
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(
        Thread.ofVirtual().name("client-ping").factory());

    public AuctionClient(Config config, Tls tls, int preferredServer, Listener listener) {
        this.tls = Objects.requireNonNull(tls);
        this.listener = listener == null ? new Listener() {} : listener;
        nodes = new ArrayList<>(config.nodes.values());
        if (nodes.isEmpty()) throw new IllegalArgumentException("Chưa cấu hình server");
        if (preferredServer == 0) Collections.shuffle(nodes);
        else {
            int at = 0;
            for (int i = 0; i < nodes.size(); i++) if (nodes.get(i).id() == preferredServer) at = i;
            Collections.rotate(nodes, -at);
        }
    }

    public synchronized void start() {
        if (started || closed) return;
        started = true;
        network = Thread.ofVirtual().name("client-reader").start(this::connectLoop);
        heartbeat.scheduleWithFixedDelay(() -> {
            if (!online) return;
            SSLSocket current = socket;
            try { exchange(new Message("PING"), current, 8000); }
            catch (Exception ignored) { disconnect(current); }
        }, 5, 5, TimeUnit.SECONDS);
    }

    private void connectLoop() {
        int next = 0;
        while (!closed) {
            SSLSocket connected = null;
            try {
                Config.Node target = nodes.get(next++ % nodes.size());
                connected = tls.connect(target.clientAddress(), 1500);
                connected.setSoTimeout(15000);
                state.lock();
                try {
                    if (closed) { connected.close(); break; }
                    socket = connected; server = target;
                } finally { state.unlock(); }
                SSLSocket current = connected;
                // Khôi phục cần chờ phản hồi, nên giao cho luồng khác; chỉ luồng này được đọc.
                restoring = Thread.ofVirtual().name("client-restore").unstarted(() -> restore(current));
                restoring.start();
                DataInputStream in = new DataInputStream(connected.getInputStream());
                while (!closed && socket == connected) {
                    Message m = Message.read(in, Message.MAX);
                    if (!m.get("rid").isEmpty()) {
                        delivery.lock();
                        try { rememberVersions(m); } finally { delivery.unlock(); }
                        CompletableFuture<Message> future = pending.remove(m.get("rid"));
                        if (future != null) future.complete(m);
                    } else notifyMessage(m);
                }
            } catch (IOException ignored) {
                // Đổi server theo vòng tròn, tránh dồn mọi client về một máy.
            } finally { disconnect(connected); }
            if (!closed) try { Thread.sleep(250); } catch (InterruptedException e) { break; }
        }
    }

    private void restore(SSLSocket current) {
        try {
            identity.lock();
            try {
                if (!user.isEmpty()) {
                    Message reply = exchange(Message.of("LOGIN", "user", user, "password", password), current, 8000);
                    role = reply.get("role");
                }
                for (String id : watches) {
                    try {
                        Message snapshot = exchange(Message.of("WATCH", "auction", id), current, 8000);
                        notifyMessage(snapshot);
                    } catch (ServerException e) {
                        if (!e.code.equals("NOT_FOUND")) throw e;
                        watches.remove(id);
                    }
                }
                state.lock();
                try {
                    if (closed || socket != current) return;
                    online = true; stateChanged.signalAll();
                } finally { state.unlock(); }
                notifyConnection(true);
            } finally { identity.unlock(); }
        } catch (Exception e) { disconnect(current); }
    }

    private Message exchange(Message original, SSLSocket current, long timeout) throws IOException, ServerException {
        String rid = UUID.randomUUID().toString();
        Message m = copy(original).put("rid", rid);
        CompletableFuture<Message> future = new CompletableFuture<>();
        writeLock.lock();
        try {
            if (closed || current == null || socket != current) throw new IOException("Mất kết nối server");
            pending.put(rid, future);
            try { m.write(current.getOutputStream()); }
            catch (IOException e) { pending.remove(rid); disconnect(current); throw e; }
        } finally { writeLock.unlock(); }
        try {
            Message reply = future.get(Math.max(1, timeout), TimeUnit.MILLISECONDS);
            if (reply.isError()) throw new ServerException(reply);
            return reply;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new IOException("Đã ngắt chờ phản hồi", e);
        } catch (ExecutionException e) { throw new IOException("Mất kết nối khi chờ phản hồi", e.getCause()); }
        catch (TimeoutException e) { disconnect(current); throw new IOException("Hết thời gian chờ phản hồi", e); }
        finally { pending.remove(rid); }
    }

    private SSLSocket awaitOnline(long deadline) throws IOException {
        start();
        state.lock();
        try {
            while (!online && !closed) {
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new IOException("Chưa kết nối được server");
                try { stateChanged.awaitNanos(left); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Đã ngắt chờ kết nối", e); }
            }
            if (closed) throw new IOException("Client đã đóng");
            return socket;
        } finally { state.unlock(); }
    }

    public Message request(Message m) throws ServerException, IOException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        SSLSocket current = awaitOnline(end);
        return exchange(m, current, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()));
    }

    public Message command(Message m) throws ServerException, IOException {
        Message command = copy(m);
        if (command.get("op").isEmpty()) {
            synchronized (m) {
                if (m.get("op").isEmpty()) m.put("op", UUID.randomUUID());
                command.put("op", m.get("op"));
            }
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!closed && System.nanoTime() < end) {
            try {
                SSLSocket current = awaitOnline(end);
                return exchange(command, current, Math.min(8000, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime())));
            } catch (ServerException e) { if (!e.code.equals("RETRY")) throw e; }
            catch (IOException e) { if (Thread.currentThread().isInterrupted()) throw e; }
            try { Thread.sleep(100); } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); throw new IOException("Đã ngắt; chưa biết kết quả lệnh", e);
            }
        }
        throw new IOException(closed ? "Client đã đóng: chưa biết kết quả lệnh" : "Hết 30 giây: chưa biết kết quả lệnh; hãy gửi lại cùng op");
    }

    public void login(String user, String password) throws ServerException, IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        boolean prepared = false;
        while (true) {
            SSLSocket current = awaitOnline(deadline);
            identity.lock();
            try {
                if (!prepared) {
                    delivery.lock();
                    try {
                        // Server phát kết quả trước OK LOGIN, nên phải xóa trước khi gửi tài khoản mới.
                        if (!this.user.equals(user)) notifications.clear();
                        prepared = true;
                    } finally { delivery.unlock(); }
                }
                Message reply = exchange(Message.of("LOGIN", "user", user, "password", password), current,
                    TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                this.user = user; this.password = password; role = reply.get("role");
                return;
            } catch (ServerException e) {
                if (!e.code.equals("RETRY") || System.nanoTime() >= deadline) throw e;
                disconnect(current);
            } catch (IOException e) {
                if (closed || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) throw e;
                disconnect(current);
            } finally { identity.unlock(); }
        }
    }
    public void register(String user, String password) throws ServerException, IOException {
        command(Message.of("REGISTER", "user", user, "password", password));
    }
    public Message watch(String auctionId) throws ServerException, IOException {
        watches.add(auctionId);
        try { return request(Message.of("WATCH", "auction", auctionId)); }
        catch (ServerException e) { watches.remove(auctionId); throw e; }
    }
    public void unwatch(String auctionId) {
        watches.remove(auctionId);
        try { request(Message.of("UNWATCH", "auction", auctionId)); } catch (Exception ignored) {}
    }
    public String user() { return user; }
    /** STATUS phải tới đúng máy; truy vấn ngắn hạn này không thay socket của phiên đăng nhập. */
    public Message statusAt(Config.Node target) throws IOException, ServerException {
        if(!role.equals("ADMIN")) throw new ServerException(Message.error("FORBIDDEN","Chỉ ADMIN được giám sát."));
        if(online && server!=null && target.id()==server.id()) return request(new Message("STATUS"));
        try(SSLSocket direct=tls.connect(target.clientAddress(),1500)) {
            direct.setSoTimeout(2500); DataInputStream in=new DataInputStream(direct.getInputStream());
            for(Message request:List.of(Message.of("LOGIN","user",user,"password",password),new Message("STATUS"))) {
                String id=UUID.randomUUID().toString(); request.put("rid",id).write(direct.getOutputStream());
                while(true) { Message reply=Message.read(in,Message.MAX); if(!id.equals(reply.get("rid"))) continue;
                    if(reply.isError()) throw new ServerException(reply);
                    if(request.type.equals("STATUS")) return reply; break;
                }
            }
        }
        throw new IOException("Không nhận được trạng thái server.");
    }
    public String role() { return role; }
    public Config.Node server() { return server; }
    public boolean online() { return online; }
    private static Message copy(Message m) {
        Message result = new Message(m.type); result.fields.putAll(m.fields);
        for (Map<String, String> row : m.rows) result.rows.add(new LinkedHashMap<>(row));
        return result;
    }
    private void disconnect(SSLSocket current) {
        if (current == null) return;
        boolean wasOnline;
        writeLock.lock();
        try {
            state.lock();
            try {
                if (socket != current) { try { current.close(); } catch (IOException ignored) {} return; }
                wasOnline = online; online = false; socket = null; stateChanged.signalAll();
            } finally { state.unlock(); }
            try { current.close(); } catch (IOException ignored) {}
            pending.forEach((id, future) -> future.completeExceptionally(new IOException("Mất kết nối server")));
            pending.clear();
        } finally { writeLock.unlock(); }
        if (wasOnline) notifyConnection(false);
    }
    private void notifyMessage(Message m) {
        delivery.lock();
        try {
            // Kết quả cá nhân có thể được phát lại sau LOGIN dù ảnh chụp đã mới hơn.
            boolean personal = Set.of("WON", "LOST", "OUTBID").contains(m.type);
            if (personal) {
                if (m.get("version").isEmpty()) return;
                if (!notifications.add(m.type + ":" + m.get("id") + ":" + m.get("version"))) return;
            } else if (!m.get("id").isEmpty() && !m.get("version").isEmpty()
                    && m.num("version") < versions.getOrDefault(m.get("id"), -1L)) return;
            rememberVersions(m);
            try { listener.onMessage(m); } catch (RuntimeException ignored) {}
        } finally { delivery.unlock(); }
    }
    private void rememberVersions(Message m) {
        rememberVersion(m.fields);
        for (Map<String, String> row : m.rows) rememberVersion(row);
    }
    private void rememberVersion(Map<String, String> fields) {
        String id = fields.getOrDefault("id", ""), value = fields.getOrDefault("version", "");
        if (id.isEmpty() || value.isEmpty()) return;
        try { versions.merge(id, Long.parseLong(value), Math::max); }
        catch (NumberFormatException ignored) {}
    }
    private void notifyConnection(boolean value) { try { listener.onConnection(value, server); } catch (RuntimeException ignored) {} }
    @Override public void close() {
        closed = true;
        state.lock();
        try { stateChanged.signalAll(); } finally { state.unlock(); }
        heartbeat.shutdownNow(); disconnect(socket);
        if (network != null) network.interrupt();
        Thread restore = restoring;
        if (restore != null) restore.interrupt();
        join(network); join(restore);
        password = "";
    }
    private static void join(Thread thread) {
        if (thread == null || thread == Thread.currentThread()) return;
        try { thread.join(1000); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
