package vn.nhom05.auction.server;

import vn.nhom05.auction.auction.Auction;
import vn.nhom05.auction.common.*;
import java.io.IOException;
import java.net.*;
import java.nio.channels.DatagramChannel;
import java.security.*;
import java.util.*;

/**
 * Phát giá mới bằng UDP Multicast: gửi một gói, mọi bảng giá trong LAN cùng nhận.
 * UDP có thể mất gói và ai cũng gửi được, nên mỗi gói mang chữ ký số của cụm và được phát lại định kỳ.
 * Đây là kênh hiển thị phụ; đặt giá luôn đi qua TCP.
 */
public final class PriceMulticast implements AutoCloseable {
    private final DatagramSocket socket;
    private final InetSocketAddress group;
    private final PrivateKey key;
    private record Pending(Auction auction, long time) { }
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final Thread sender;
    private boolean closed;

    public PriceMulticast(Config config, Config.Node self, Tls tls) throws IOException {
        group = group(config);
        key = tls.privateKey;
        // Nhóm là IPv4; socket hai họ địa chỉ có thể chọn nhầm IPv6 trên card Windows chỉ bật IPv4.
        socket = DatagramChannel.open(StandardProtocolFamily.INET).socket();
        try {
            NetworkInterface nic = NetworkInterface.getByInetAddress(InetAddress.getByName(self.host()));
            if (nic != null) socket.setOption(StandardSocketOptions.IP_MULTICAST_IF, nic);
            socket.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 1); // không ra khỏi mạng LAN
            socket.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);
        } catch (IOException | RuntimeException e) { socket.close(); throw e; }
        sender = new Thread(this::sendLoop, "multicast");
        sender.setDaemon(true); sender.start();
    }

    static InetSocketAddress group(Config config) throws UnknownHostException {
        String[] p = config.get("multicast", "230.5.5.5:7400").split(":");
        return new InetSocketAddress(InetAddress.getByName(p[0]), Integer.parseInt(p[1]));
    }

    public void send(Auction a, long time) {
        synchronized (pending) {
            if (closed) return;
            Pending old = pending.get(a.id());
            // Bảng giá chỉ cần bản mới nhất, không xếp hàng ký mọi giá trung gian.
            if (old == null || a.version() > old.auction().version()
                    || a.version() == old.auction().version() && time > old.time()) {
                pending.put(a.id(), new Pending(a, time)); pending.notifyAll();
            }
        }
    }

    private void sendLoop() {
        while (true) {
            Pending update;
            synchronized (pending) {
                while (pending.isEmpty() && !closed) {
                    try { pending.wait(); } catch (InterruptedException e) { return; }
                }
                if (closed) return;
                var first = pending.entrySet().iterator();
                update = first.next().getValue(); first.remove();
            }
            Auction a = update.auction(); long time = update.time();
            try {
                byte[] body = Message.of("PRICE", "id", a.id(), "name", a.name(), "price", a.price(), "leader", a.leader(), "bids", a.bidCount(),
                        "state", a.state() != Auction.State.RUNNING ? a.state().name() : time < a.startAt() ? "WAITING" : "RUNNING",
                        "remainMs", Math.max(0, a.endAt() - time), "startsInMs", Math.max(0, a.startAt() - time),
                        "version", a.version(), "time", time).encode();
                Signature s = Signature.getInstance("SHA256withRSA");
                s.initSign(key);
                s.update(body);
                byte[] packet = join(s.sign(), body);
                socket.send(new DatagramPacket(packet, packet.length, group));
            } catch (IOException | GeneralSecurityException e) { /* mất một gói hiển thị không ảnh hưởng đấu giá */ }
        }
    }

    /** Gói UDP: 2 byte độ dài chữ ký, chữ ký, nội dung. */
    private static byte[] join(byte[] signature, byte[] body) {
        byte[] out = new byte[2 + signature.length + body.length];
        out[0] = (byte) (signature.length >> 8);
        out[1] = (byte) signature.length;
        System.arraycopy(signature, 0, out, 2, signature.length);
        System.arraycopy(body, 0, out, 2 + signature.length, body.length);
        return out;
    }

    /** @return nội dung gói, hoặc null nếu chữ ký sai */
    public static Message open(byte[] data, int length, PublicKey key) {
        try {
            int n = (data[0] & 0xff) << 8 | data[1] & 0xff;
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(key);
            s.update(data, 2 + n, length - 2 - n);
            return s.verify(data, 2, n) ? Message.decode(Arrays.copyOfRange(data, 2 + n, length)) : null;
        } catch (GeneralSecurityException | IOException | RuntimeException e) { return null; }
    }

    public static MulticastSocket join(Config config) throws IOException {
        InetSocketAddress group = group(config);
        MulticastSocket socket = new MulticastSocket(group.getPort());
        int joined = 0;
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            try { if (nic.isUp() && nic.supportsMulticast() && nic.inetAddresses().anyMatch(a -> a instanceof Inet4Address)) { socket.joinGroup(group, nic); joined++; } }
            catch (IOException ignored) { /* card mạng ảo không hỗ trợ */ }
        }
        if (joined == 0) { socket.close(); throw new IOException("Không có card mạng nào hỗ trợ Multicast"); }
        return socket;
    }

    @Override public void close() {
        synchronized (pending) { closed = true; pending.clear(); pending.notifyAll(); }
        socket.close(); sender.interrupt();
    }
}
