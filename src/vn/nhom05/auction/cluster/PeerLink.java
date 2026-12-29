package vn.nhom05.auction.cluster;

import vn.nhom05.auction.common.*;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Gọi sang một server khác theo kiểu hỏi – đáp. Giữ lại kết nối rảnh để khỏi bắt tay TLS mỗi lần. */
final class PeerLink implements Closeable {
    private record Connection(SSLSocket socket, DataInputStream in, OutputStream out) { }

    private final Tls tls;
    private final Config.Node peer;
    private final ConcurrentLinkedDeque<Connection> idle = new ConcurrentLinkedDeque<>();
    private volatile boolean closed;
    private final Set<SSLSocket> active = ConcurrentHashMap.newKeySet();
    private final Set<SSLSocket> forwarding = ConcurrentHashMap.newKeySet();
    private volatile long forwardEpoch;

    PeerLink(Tls tls, Config.Node peer) { this.tls = tls; this.peer = peer; }

    /** Mọi gói nội bộ gửi lại nhiều lần vẫn an toàn, nên kết nối cũ bị đứt thì thử lại một lần bằng kết nối mới. */
    Message call(Message request, int timeoutMs) throws IOException {
        return call(request, timeoutMs, -1);
    }

    long forwardEpoch() { return forwardEpoch; }

    /** FORWARD và SYNC đều phụ thuộc chủ hiện tại nên cùng bị hủy khi đổi chủ. */
    Message callForward(Message request, int timeoutMs, long epoch) throws IOException {
        return call(request, timeoutMs, epoch);
    }

    private Message call(Message request, int timeoutMs, long epoch) throws IOException {
        if (closed) throw new IOException("Kênh nội bộ đã đóng");
        checkForward(epoch);
        Connection old = idle.pollFirst();
        if (old != null) {
            try { return exchange(old, request, timeoutMs, epoch); }
            catch (java.net.SocketTimeoutException e) { throw e; }
            catch (IOException e) { checkForward(epoch); drain(); }
        }
        SSLSocket s = tls.connectPeer(peer.peerAddress(), 1000);
        s.setSoLinger(true, 0);
        if (closed) { s.close(); throw new IOException("Kênh nội bộ đã đóng"); }
        return exchange(new Connection(s, new DataInputStream(new BufferedInputStream(s.getInputStream())), s.getOutputStream()), request, timeoutMs, epoch);
    }

    private Message exchange(Connection c, Message request, int timeoutMs, long epoch) throws IOException {
        active.add(c.socket);
        if (epoch >= 0) forwarding.add(c.socket);
        boolean reusable = false;
        try {
            if (closed) throw new IOException("Kênh nội bộ đã đóng");
            checkForward(epoch);
            c.socket.setSoTimeout(timeoutMs);
            request.write(c.out);
            Message reply = Message.read(c.in, Message.MAX);
            checkForward(epoch);
            reusable = true;
            return reply;
        } catch (IOException | RuntimeException e) { c.socket.close(); throw e; }
        finally {
            active.remove(c.socket); forwarding.remove(c.socket);
            // Chỉ công bố socket rảnh sau khi gỡ dấu yêu cầu cũ, tránh xóa nhầm dấu của người dùng kế tiếp.
            if (reusable) {
                if (closed || (epoch >= 0 && epoch != forwardEpoch)) c.socket.close();
                else idle.addFirst(c);
            }
        }
    }

    private void checkForward(long epoch) throws IOException {
        if (epoch >= 0 && epoch != forwardEpoch) throw new IOException("Đã đổi Server chủ");
    }

    void cancelForwards() {
        forwardEpoch++;
        forwarding.forEach(s -> { try { s.close(); } catch (IOException ignored) { } });
    }

    private void drain() {
        for (Connection c; (c = idle.pollFirst()) != null; ) try { c.socket.close(); } catch (IOException ignored) { }
    }

    @Override public void close() {
        closed = true;
        active.forEach(s -> { try { s.close(); } catch (IOException ignored) { } });
        drain();
    }
}
