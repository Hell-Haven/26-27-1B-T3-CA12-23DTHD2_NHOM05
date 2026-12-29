package vn.nhom05.auction;

import vn.nhom05.auction.common.*;
import vn.nhom05.auction.cluster.LogStore;
import java.io.IOException;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;

/** Tiện ích kiểm thử độc lập, chỉ cần JDK; lỗi không bị nuốt nên main trả mã khác 0. */
public final class TestKit {
    private TestKit() { }
    @FunctionalInterface public interface Checked { void run() throws Exception; }
    public static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    public static void equal(Object expected, Object actual, String message) {
        check(Objects.equals(expected, actual), message + ": mong " + expected + ", nhận " + actual);
    }
    public static void run(String name, Checked test) throws Exception {
        long start = System.nanoTime();
        test.run();
        System.out.printf("ĐẠT %s (%d ms)%n", name, (System.nanoTime() - start) / 1_000_000);
    }
    public static <T extends Throwable> T expect(Class<T> type, Checked action) throws Exception {
        try { action.run(); }
        catch (Throwable e) { if (type.isInstance(e)) return type.cast(e); throw e; }
        throw new AssertionError("Thiếu lỗi " + type.getSimpleName());
    }
    public static void await(String message, long timeoutMs, BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= end) throw new AssertionError("Hết thời gian: " + message);
            Thread.sleep(25);
        }
    }
    public static void await(String message, Duration timeout, BooleanSupplier condition) throws Exception {
        await(message, timeout.toMillis(), condition);
    }
    public static Path tempDir(String name) throws Exception {
        Path root = Path.of(System.getProperty("test.work", "build/tests")).toAbsolutePath();
        Files.createDirectories(root);
        return Files.createTempDirectory(root, name + "-");
    }
    public record Fixture(Path dir, Path configFile, Config config, Tls serverTls, Tls clientTls) { }
    /** Khóa chỉ phục vụ kiểm thử và không được in ra. */
    public static Fixture fixture(Path dir, int clientBase, int peerBase) throws Exception {
        Files.createDirectories(dir);
        String password = UUID.randomUUID().toString();
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool.exe");
        if (!Files.exists(keytool)) keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        command(List.of(keytool.toString(), "-genkeypair", "-alias", "cluster", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost", "-storetype", "PKCS12",
                "-keystore", dir.resolve("cluster.p12").toString(), "-storepass", password, "-keypass", password));
        command(List.of(keytool.toString(), "-exportcert", "-alias", "cluster", "-keystore", dir.resolve("cluster.p12").toString(),
                "-storepass", password, "-file", dir.resolve("server.crt").toString()));
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= 3; i++) text.append("server.").append(i).append("=127.0.0.1:").append(clientBase + i - 1)
                .append(':').append(peerBase + i - 1).append('\n');
        text.append("keystore.password=").append(password).append("\nadmin.password=test-admin-123\ndemo=false\nmulticast=off\nextendSeconds=0\n");
        Path file = dir.resolve("cluster.properties");
        Files.writeString(file, text);
        Config config = Config.load(file);
        return new Fixture(dir, file, config, Tls.forServer(config), Tls.forClient(dir.resolve("server.crt")));
    }
    private static void command(List<String> args) throws Exception {
        Process p = new ProcessBuilder(args).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!p.waitFor(30, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new AssertionError("keytool quá thời gian"); }
        check(p.exitValue() == 0, "keytool thất bại");
    }
    public static void main(String[] args) throws Exception {
        run("tự kiểm tra TestKit", () -> { equal(1, 1, "so sánh"); expect(AssertionError.class, () -> check(false, "thử")); });
    }
    /** Ghi nhận ranh giới force thật; kill tiến trình không mô phỏng được mất cache đĩa của hệ điều hành. */
    public static ForceChannel recordForces(LogStore store) throws Exception {
        var field = LogStore.class.getDeclaredField("file"); field.setAccessible(true);
        ForceChannel channel = new ForceChannel((FileChannel) field.get(store)); field.set(store, channel);
        return channel;
    }
    public static ForceChannel recordForces(vn.nhom05.auction.cluster.ReplicaNode node) throws Exception {
        var field = node.getClass().getDeclaredField("store"); field.setAccessible(true);
        synchronized (node) { return recordForces((LogStore) field.get(node)); }
    }
    public static final class ForceGate {
        public final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    }
    public static final class ForceChannel extends FileChannel {
        private final FileChannel target;
        public volatile int forces;
        private ForceGate nextGate;
        private ForceChannel(FileChannel target) { this.target = target; }
        public synchronized ForceGate blockNextForce() {
            check(nextGate == null, "chỉ chặn một lần force đang chờ");
            nextGate = new ForceGate(); return nextGate;
        }
        @Override public void force(boolean metadata) throws IOException {
            ForceGate gate;
            synchronized (this) { gate = nextGate; nextGate = null; }
            if (gate != null) {
                gate.entered.countDown();
                try { gate.release.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Đã ngắt force mô phỏng", e); }
            }
            target.force(metadata); forces++;
        }
        @Override public int read(ByteBuffer b) throws IOException { return target.read(b); }
        @Override public int read(ByteBuffer b, long p) throws IOException { return target.read(b, p); }
        @Override public long read(ByteBuffer[] b, int o, int n) throws IOException { return target.read(b, o, n); }
        @Override public int write(ByteBuffer b) throws IOException { return target.write(b); }
        @Override public int write(ByteBuffer b, long p) throws IOException { return target.write(b, p); }
        @Override public long write(ByteBuffer[] b, int o, int n) throws IOException { return target.write(b, o, n); }
        @Override public long position() throws IOException { return target.position(); }
        @Override public FileChannel position(long p) throws IOException { target.position(p); return this; }
        @Override public long size() throws IOException { return target.size(); }
        @Override public FileChannel truncate(long n) throws IOException { target.truncate(n); return this; }
        @Override public long transferTo(long p, long n, WritableByteChannel c) throws IOException { return target.transferTo(p, n, c); }
        @Override public long transferFrom(ReadableByteChannel c, long p, long n) throws IOException { return target.transferFrom(c, p, n); }
        @Override public MappedByteBuffer map(MapMode m, long p, long n) throws IOException { return target.map(m, p, n); }
        @Override public FileLock lock(long p, long n, boolean s) throws IOException { return target.lock(p, n, s); }
        @Override public FileLock tryLock(long p, long n, boolean s) throws IOException { return target.tryLock(p, n, s); }
        @Override protected void implCloseChannel() throws IOException { target.close(); }
    }
}
