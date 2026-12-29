package vn.nhom05.auction.server;

import vn.nhom05.auction.common.Message;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Hàng đợi riêng theo byte: client chậm không giữ luồng áp dụng nhật ký hoặc bầu chọn. */
final class ClientSession {
    private static final AtomicLong NEXT_ORDER = new AtomicLong();
    private static final int MAX_PENDING_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PENDING_PACKETS = 5000;
    final SSLSocket socket;
    final String address;
    final long connectedAt = System.currentTimeMillis();
    final long connectionOrder = NEXT_ORDER.incrementAndGet();
    final Set<String> watching = ConcurrentHashMap.newKeySet();
    volatile String user;
    volatile String role = "";
    private final Consumer<ClientSession> onClose;
    private final BlockingQueue<byte[]> outgoing = new LinkedBlockingQueue<>(MAX_PENDING_PACKETS);
    private final AtomicLong pendingBytes = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    ClientSession(SSLSocket socket, Consumer<ClientSession> onClose) {
        this.socket = socket;
        this.address = socket.getInetAddress().getHostAddress();
        this.onClose = onClose;
    }

    static byte[] frame(Message m) {
        byte[] body = m.encode(), frame = new byte[4 + body.length];
        java.nio.ByteBuffer.wrap(frame).putInt(body.length).put(body);
        return frame;
    }

    void send(Message m) { send(frame(m)); }

    void send(byte[] frame) {
        if (closed.get()) return;
        long size = pendingBytes.addAndGet(frame.length);
        if (size > MAX_PENDING_BYTES || !outgoing.offer(frame)) {
            pendingBytes.addAndGet(-frame.length);
            close();
        }
    }

    void writeLoop() {
        try {
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());
            while (!closed.get()) {
                byte[] frame = outgoing.poll(1, TimeUnit.SECONDS);
                if (frame == null) continue;
                try { out.write(frame); out.flush(); }
                finally { pendingBytes.addAndGet(-frame.length); }
            }
        } catch (IOException e) { close(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    void close() {
        if (!closed.compareAndSet(false, true)) return;
        onClose.accept(this);
        outgoing.clear();
        // TLS close có thể chờ khóa ghi đang bị TCP chặn, nên luôn đóng ở luồng riêng.
        Thread.ofVirtual().start(() -> { try { socket.close(); } catch (IOException ignored) { } });
    }
}
