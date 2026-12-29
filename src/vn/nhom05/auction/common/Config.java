package vn.nhom05.auction.common;

import java.io.IOException;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;

/** Đọc config/cluster.properties (server) hoặc config/client.properties (client). */
public final class Config {
    public record Node(int id, String host, int clientPort, int peerPort) {
        public InetSocketAddress clientAddress() { return new InetSocketAddress(host, clientPort); }
        public InetSocketAddress peerAddress() { return new InetSocketAddress(host, peerPort); }
        @Override public String toString() { return "Server " + id + " (" + host + ":" + clientPort + ")"; }
    }

    public final Path dir;
    public final SortedMap<Integer, Node> nodes = new TreeMap<>();
    private final Properties props = new Properties();

    private Config(Path dir) { this.dir = dir; }

    public static Config load(Path file) throws IOException {
        Config c = new Config(file.toAbsolutePath().getParent());
        try (Reader r = Files.newBufferedReader(file)) { c.props.load(r); }
        for (String key : c.props.stringPropertyNames()) {
            if (!key.startsWith("server.")) continue;
            String[] p = c.props.getProperty(key).trim().split(":");
            int id = Integer.parseInt(key.substring(7));
            c.nodes.put(id, new Node(id, p[0], Integer.parseInt(p[1]), p.length > 2 ? Integer.parseInt(p[2]) : 0));
        }
        if (c.nodes.isEmpty()) throw new IOException("Chưa khai báo server nào trong " + file);
        return c;
    }

    /** Dùng trong kiểm thử, không cần file. */
    public static Config of(Path dir, Collection<Node> nodes, Map<String, String> values) {
        Config c = new Config(dir);
        nodes.forEach(n -> c.nodes.put(n.id(), n));
        c.props.putAll(values);
        return c;
    }

    public String get(String key, String fallback) { return props.getProperty(key, fallback).trim(); }
    public int getInt(String key, int fallback) { return Integer.parseInt(get(key, String.valueOf(fallback))); }
}
