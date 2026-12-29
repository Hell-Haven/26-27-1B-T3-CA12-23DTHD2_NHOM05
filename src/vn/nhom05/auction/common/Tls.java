package vn.nhom05.auction.common;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;

/**
 * Tạo SSLSocket. Cụm dùng một chứng chỉ tự ký; client chỉ tin đúng chứng chỉ đó (config/server.crt),
 * nên máy khác trong LAN không thể giả làm server.
 */
public final class Tls {
    private static final String[] PROTOCOLS = {"TLSv1.3"};
    private final SSLContext context;
    public final PrivateKey privateKey; // null ở phía client
    public final Certificate certificate;

    private Tls(SSLContext context, PrivateKey key, Certificate cert) {
        this.context = context; this.privateKey = key; this.certificate = cert;
    }

    /** Phía server: có khóa bí mật của cụm. */
    public static Tls forServer(Config config) throws GeneralSecurityException, IOException {
        char[] password = config.get("keystore.password", "").toCharArray();
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(config.dir.resolve("cluster.p12"))) { store.load(in, password); }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, password);
        Certificate cert = store.getCertificate("cluster");
        return new Tls(context(keys.getKeyManagers(), cert), (PrivateKey) store.getKey("cluster", password), cert);
    }

    /** Phía client: chỉ có chứng chỉ công khai. */
    public static Tls forClient(Path certFile) throws GeneralSecurityException, IOException {
        Certificate cert;
        try (InputStream in = Files.newInputStream(certFile)) { cert = CertificateFactory.getInstance("X.509").generateCertificate(in); }
        return new Tls(context(null, cert), null, cert);
    }

    private static SSLContext context(KeyManager[] keys, Certificate trusted) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("cluster", trusted);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys, trust.getTrustManagers(), null);
        return context;
    }

    /** @param clusterOnly true cho cổng nội bộ: bên gọi phải chứng minh cũng giữ khóa của cụm. */
    public SSLServerSocket listen(InetSocketAddress address, boolean clusterOnly) throws IOException {
        SSLServerSocket server = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
        server.setEnabledProtocols(PROTOCOLS);
        server.setNeedClientAuth(clusterOnly);
        server.bind(address, 1024); // hàng đợi đủ lớn cho hàng trăm client vào cùng lúc
        return server;
    }

    public SSLSocket connect(InetSocketAddress address, int timeoutMs) throws IOException {
        return connect(address, timeoutMs, Math.max(timeoutMs, 5000));
    }

    /** Kênh nội bộ phải phát hiện server treo sớm, không kéo dài thời gian bắt tay như client. */
    public SSLSocket connectPeer(InetSocketAddress address, int timeoutMs) throws IOException {
        return connect(address, timeoutMs, timeoutMs);
    }

    private SSLSocket connect(InetSocketAddress address, int timeoutMs, int handshakeMs) throws IOException {
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket();
        try {
            socket.connect(new InetSocketAddress(address.getHostString(), address.getPort()), timeoutMs);
            socket.setSoTimeout(handshakeMs);
            socket.setTcpNoDelay(true);
            socket.setEnabledProtocols(PROTOCOLS);
            socket.startHandshake();
            return socket;
        } catch (IOException e) { socket.close(); throw e; }
    }
}
