package vn.nhom05.auction.tools;

import vn.nhom05.auction.client.AuctionClient;
import vn.nhom05.auction.common.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Tải thật qua TLS; mỗi client có tài khoản, kết nối và tác vụ riêng. */
public final class LoadTest {
    private record Accepted(String user, long amount, String index) {}
    private static final class Observer implements AuctionClient.Listener {
        final Map<String, String> ended = new ConcurrentHashMap<>();
        final AtomicBoolean changed = new AtomicBoolean();
        @Override public void onMessage(Message m) {
            if (m.type.equals("UPDATE") && m.get("state").equals("ENDED")) {
                String result = m.get("leader") + ":" + m.get("price");
                String old = ended.putIfAbsent(m.get("id"), result);
                if (old != null && !old.equals(result)) changed.set(true);
            }
        }
    }
    private final List<AuctionClient> clients = new ArrayList<>();
    private final List<Observer> observers = new ArrayList<>();
    private final Map<String, Accepted> accepted = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> errors = new ConcurrentHashMap<>();
    private final Queue<Long> latencies = new ConcurrentLinkedQueue<>();
    private final AtomicInteger serial = new AtomicInteger(), failures = new AtomicInteger();
    private final AtomicBoolean broken = new AtomicBoolean();

    public static void main(String[] args) throws Exception {
        int count = args.length > 0 ? Integer.parseInt(args[0]) : 300;
        int rounds = args.length > 1 ? Integer.parseInt(args[1]) : 5;
        Path dir = Path.of(args.length > 2 ? args[2] : "config");
        int hold = 0;
        for (int i = 3; i < args.length; i++) {
            if (args[i].equals("--hold") && i + 1 < args.length) hold = Integer.parseInt(args[++i]);
            else throw new IllegalArgumentException("Dùng: LoadTest [số client] [lượt/client] [config] [--hold giây]");
        }
        if (count < 2 || rounds < 1 || hold < 0) throw new IllegalArgumentException("Cần ít nhất 2 client, 1 lượt và thời gian không âm");
        LoadTest test = new LoadTest();
        boolean ok;
        try { ok = test.run(count, rounds, dir, hold); }
        finally { test.clients.forEach(AuctionClient::close); }
        if (!ok) System.exit(1);
    }

    private boolean run(int count, int rounds, Path dir, int hold) throws Exception {
        Config config = Config.load(dir.resolve("client.properties"));
        Tls tls = Tls.forClient(dir.resolve("server.crt"));
        List<Integer> ids = new ArrayList<>(config.nodes.keySet());
        if (ids.size() != 3) throw new IllegalArgumentException("Kiểm thử này cần đúng ba server");
        String prefix = "lt" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String password = UUID.randomUUID().toString();
        try (AuctionClient seller = new AuctionClient(config, tls, ids.getFirst(), null)) {
            seller.start(); seller.register(prefix + "s", password); seller.login(prefix + "s", password);
            // Chuẩn bị ngoài khoảng đo; giới hạn đồng thời để chi phí băm không làm nghẽn cụm.
            try (ExecutorService setup = Executors.newVirtualThreadPerTaskExecutor()) {
                Semaphore slots = new Semaphore(12);
                AtomicInteger prepared = new AtomicInteger();
                List<Future<?>> jobs = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    int number = i;
                    Observer observer = new Observer(); observers.add(observer);
                    AuctionClient c = new AuctionClient(config, tls, ids.get(i % 3), observer);
                    clients.add(c);
                    jobs.add(setup.submit(() -> {
                        slots.acquire();
                        try {
                            c.start(); c.register(prefix + "_" + number, password);
                            c.login(prefix + "_" + number, password);
                            int done = prepared.incrementAndGet();
                            if (done % 50 == 0) System.out.println("Đã chuẩn bị " + done + "/" + count + " client");
                        } finally { slots.release(); }
                        return null;
                    }));
                }
                for (Future<?> job : jobs) job.get();
            }
            String auction = seller.command(Message.of("CREATE", "name", "Kiểm thử tải " + prefix, "desc", "Phiên kiểm chứng tự động",
                "startPrice", 1, "step", 1, "durationSec", Math.max(12, hold + 8), "delaySec", 0)).get("auction");
            for (AuctionClient c : clients) watchEventually(c, auction, 15000);
            System.out.println("SẴN SÀNG: " + count + " client, phiên " + auction + ", giữ tải " + hold + " giây");
            CountDownLatch ready = new CountDownLatch(count), go = new CountDownLatch(1);
            long start;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> jobs = new ArrayList<>();
                AtomicLong until = new AtomicLong();
                for (AuctionClient c : clients) jobs.add(workers.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        int sent = 0;
                        do {
                            long amount = 2L + serial.getAndIncrement() / 2; // hai lượt cố ý trùng giá
                            String key = c.user() + ":" + amount;
                            long at = System.nanoTime();
                            try {
                                Message result = c.command(Message.of("BID", "auction", auction, "amount", amount));
                                accepted.put(key, new Accepted(c.user(), amount, result.get("index")));
                            } catch (AuctionClient.ServerException e) {
                                errors.computeIfAbsent(e.code, k -> new AtomicInteger()).incrementAndGet();
                            } catch (Exception e) {
                                errors.computeIfAbsent("IO_UNKNOWN", k -> new AtomicInteger()).incrementAndGet();
                                broken.set(true);
                            } finally { latencies.add(System.nanoTime() - at); }
                            sent++;
                            if (hold > 0) Thread.sleep(150);
                        } while (hold > 0 ? System.nanoTime() < until.get() : sent < rounds);
                    } catch (InterruptedException e) { Thread.currentThread().interrupt(); broken.set(true); }
                }));
                if (!ready.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("Client không tới đủ hàng rào");
                start = System.nanoTime(); until.set(start + TimeUnit.SECONDS.toNanos(hold)); go.countDown();
                for (Future<?> job : jobs) job.get(Math.max(90, hold + 60), TimeUnit.SECONDS);
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            List<Long> times = latencies.stream().sorted().toList();
            System.out.printf(Locale.ROOT, "Lượt=%d, OK=%d, %.2f lượt/giây; độ trễ p50=%.2f ms, p95=%.2f ms, p99=%.2f ms%n",
                times.size(), accepted.size(), times.size() / seconds, percentile(times, .50), percentile(times, .95), percentile(times, .99));
            new TreeMap<>(errors).forEach((code, n) -> System.out.println("Từ chối " + code + ": " + n));
            // Đợi ENDED từ trạng thái server, không suy kết quả từ đồng hồ client.
            Set<String> winners = new HashSet<>();
            try (ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<Message>> results = new ArrayList<>();
                for (AuctionClient c : clients) results.add(readers.submit(() -> ended(c, auction, Math.max(90, hold + 60))));
                for (Future<Message> result : results) {
                    Message end = result.get();
                    if (end != null) winners.add(end.get("leader") + ":" + end.get("price"));
                    else broken.set(true);
                }
            }
            boolean pushed = observers.stream().allMatch(o -> winners.contains(o.ended.get(auction)));
            check(!broken.get() && winners.size() == 1 && pushed && observers.stream().noneMatch(o -> o.changed.get()),
                "Mọi client nhận UPDATE ENDED, người thắng không thay đổi và khớp trạng thái đọc lại");
            // Kết nối ghim từng server: không thể vô tình so sánh ba lần cùng một bản sao.
            List<List<Map<String, String>>> histories = new ArrayList<>();
            boolean completeHistory = true;
            for (Config.Node node : config.nodes.values()) {
                Config single = Config.of(dir, List.of(node), Map.of());
                try (AuctionClient probe = new AuctionClient(single, tls, node.id(), null)) {
                    probe.start();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
                    List<Map<String, String>> history = null;
                    while (System.nanoTime() < deadline) {
                        try {
                            if (probe.user().isEmpty()) probe.login(prefix + "s", password);
                            Message end = probe.watch(auction);
                            if (end.get("state").equals("ENDED")) {
                                if (end.num("bids") > 5000) completeHistory = false;
                                history = probe.request(Message.of("HISTORY", "auction", auction)).rows;
                                break;
                            }
                        } catch (Exception ignored) {}
                        Thread.sleep(250);
                    }
                    if (history != null) histories.add(history);
                    else System.out.println("Không đọc được lịch sử từ Server " + node.id());
                }
            }
            if (!completeHistory) {
                System.out.println("KHÔNG KẾT LUẬN: phiên có hơn 5000 lượt; HISTORY không chứa toàn bộ lịch sử, cần đối chiếu nhật ký server");
                return false;
            }
            check(histories.size() == 3 && histories.stream().allMatch(h -> h.equals(histories.getFirst())), "Ba server trả cùng lịch sử");
            List<Map<String, String>> history = histories.isEmpty() ? List.of() : new ArrayList<>(histories.getFirst());
            history = history.stream().sorted(Comparator.comparingLong(r -> Long.parseLong(r.get("index")))).toList();
            boolean increasing = true, known = true, unique = true, confirmed = true;
            long previous = 1;
            Map<String, Integer> occurrences = new HashMap<>();
            Set<String> indices = new HashSet<>();
            for (Map<String, String> row : history) {
                long amount = Long.parseLong(row.get("amount"));
                increasing &= amount > previous; previous = amount;
                String key = row.get("user") + ":" + amount;
                known &= accepted.containsKey(key);
                occurrences.merge(key, 1, Integer::sum);
                unique &= indices.add(row.get("index"));
            }
            for (Map.Entry<String, Accepted> entry : accepted.entrySet()) {
                Accepted a = entry.getValue();
                confirmed &= occurrences.getOrDefault(entry.getKey(), 0) == 1 && history.stream().anyMatch(r ->
                    r.get("index").equals(a.index) && r.get("user").equals(a.user) && r.get("amount").equals(Long.toString(a.amount)));
            }
            check(increasing && !history.isEmpty(), "Giá trong lịch sử tăng nghiêm ngặt");
            check(confirmed && unique && !accepted.isEmpty(), "Mọi lượt OK có trong lịch sử đúng một lần");
            check(known && occurrences.values().stream().allMatch(n -> n == 1), "Không có lượt lạ hoặc trùng trong lịch sử");
            String finalWinner = history.isEmpty() ? "" : history.getLast().get("user") + ":" + history.getLast().get("amount");
            check(winners.size() == 1 && winners.contains(finalWinner), "Người thắng là lượt cao nhất cuối cùng");
            return failures.get() == 0;
        }
    }

    private static Message watchEventually(AuctionClient c, String auction, long timeoutMs) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            try { return c.watch(auction); }
            catch (AuctionClient.ServerException e) {
                if (!e.code.equals("NOT_FOUND") || System.nanoTime() >= end) throw e;
                Thread.sleep(100);
            }
        }
    }
    private static Message ended(AuctionClient c, String auction, int timeout) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
        while (System.nanoTime() < end) {
            try {
                Message m = c.watch(auction);
                if (m.get("state").equals("ENDED")) return m;
            } catch (Exception ignored) {}
            Thread.sleep(250);
        }
        return null;
    }
    private void check(boolean result, String text) {
        System.out.println((result ? "ĐẠT: " : "KHÔNG ĐẠT: ") + text);
        if (!result) failures.incrementAndGet();
    }
    private static double percentile(List<Long> sorted, double fraction) {
        return sorted.isEmpty() ? 0 : sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * fraction) - 1)) / 1e6;
    }
}
