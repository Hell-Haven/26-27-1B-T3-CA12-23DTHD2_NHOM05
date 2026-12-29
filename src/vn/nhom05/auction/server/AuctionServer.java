package vn.nhom05.auction.server;

import vn.nhom05.auction.auction.*;
import vn.nhom05.auction.cluster.*;
import vn.nhom05.auction.common.*;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.*;

/** Một Auction Server. Chạy: AuctionServer &lt;số server&gt; [thư mục cấu hình] [thư mục dữ liệu] [--init] */
public final class AuctionServer implements Closeable {
    private final ReplicaNode node;
    private final AuctionService service;
    private final ClientServer clients;
    private final PriceMulticast multicast;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "timer"); t.setDaemon(true); return t; });

    public AuctionServer(int id, Config config, Path data) throws Exception {
        Config.Node self = config.nodes.get(id);
        if (self == null) throw new IOException("Không có server." + id + " trong cấu hình");
        Tls tls = Tls.forServer(config);
        AuctionBook book = new AuctionBook();
        node = new ReplicaNode(id, config, tls, new LogStore(data), book::apply);
        service = new AuctionService(node, book, config);
        multicast = openMulticast(config, self, tls);
        clients = new ClientServer(self, tls, node, book, service, multicast, config);
        node.start(service::handleForwarded, service::onBecamePrimary, clients::announceCluster);
        service.start();
        clients.start();
        timer.scheduleWithFixedDelay(clients::rebroadcast, 1, 1, TimeUnit.SECONDS);
    }

    private static PriceMulticast openMulticast(Config config, Config.Node self, Tls tls) {
        if (config.get("multicast", "230.5.5.5:7400").equals("off")) return null;
        try { return new PriceMulticast(config, self, tls); }
        catch (IOException e) { System.out.println("Không dùng được UDP Multicast: " + e.getMessage()); return null; }
    }

    public ReplicaNode node() { return node; }

    @Override public void close() {
        timer.shutdownNow();
        service.close();
        clients.close();
        node.close();
        if (multicast != null) multicast.close();
    }

    public static void main(String[] args) throws Exception {
        int id = Integer.parseInt(args[0]);
        Path configDir = Path.of(args.length > 1 ? args[1] : "config");
        Path data = Path.of(args.length > 2 ? args[2] : "data/server" + id);
        if (args.length > 3 && args[3].equals("--init")) { LogStore.initialize(data); return; }
        try {
            Config config = Config.load(configDir.resolve("cluster.properties"));
            new AuctionServer(id, config, data);
            System.out.println(config.nodes.get(id) + " đã chạy, dữ liệu ở " + data);
        } catch (IOException e) {
            System.err.println("KHÔNG KHỞI ĐỘNG ĐƯỢC: " + e.getMessage());
            System.exit(1);
        }
        Thread.currentThread().join();
    }
}
