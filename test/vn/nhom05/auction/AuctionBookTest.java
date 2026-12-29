package vn.nhom05.auction;

import vn.nhom05.auction.auction.*;
import vn.nhom05.auction.cluster.LogEntry;
import vn.nhom05.auction.common.Message;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import vn.nhom05.auction.cluster.LogStore;
import static vn.nhom05.auction.TestKit.*;

/** Kiểm tra luật bằng thời gian ghi sẵn, không phải chờ đồng hồ thật. */
public final class AuctionBookTest {
    private final AuctionBook a = new AuctionBook(), b = new AuctionBook();
    private long index;
    private Message apply(long ts, String type, Object... fields) {
        LogEntry e = LogEntry.create(++index, 1, ts, type, Message.of("", fields).fields, LogEntry.GENESIS);
        Message x = a.apply(e), y = b.apply(e);
        equal(x.toString(), y.toString(), "Hai sổ trả cùng kết quả");
        equal(new ArrayList<>(a.auctions()), new ArrayList<>(b.auctions()), "Hai sổ có cùng phiên");
        for (Auction auction : a.auctions()) equal(a.bids(auction.id(), 5000), b.bids(auction.id(), 5000), "Cùng lịch sử");
        return x;
    }
    private String create(long delay) {
        return apply(1000, "CREATE", "user", "seller", "name", "Sản phẩm", "desc", "Mô tả", "startPrice", 100,
                "step", 10, "delayMs", delay, "durationMs", 60000, "extendMs", 30000).get("auction");
    }
    private Message bid(String id, String user, long amount, long ts, String op) {
        return apply(ts, "BID", "auction", id, "user", user, "amount", amount, "op", op);
    }
    public static void main(String[] args) throws Exception {
        run("nhật ký định dạng cũ giữ nguyên byte và chuỗi băm", () -> {
            Path dir = tempDir("legacy-category"); LogStore.initialize(dir);
            // Dựng đúng thân dòng trước khi có category, độc lập với bộ ghi CREATE hiện tại.
            String body = "1\t1\t1000\tCREATE\t" + "0".repeat(64)
                    + "\tuser=seller\tname=Phiên cũ\tdesc=Mô tả cũ\tstartPrice=100\tstep=10\tdelayMs=0\tdurationMs=60000\textendMs=30000\top=old-create";
            String firstHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
            String next = "2\t1\t2000\tBID\t" + firstHash + "\tauction=P1\tuser=an\tamount=100\top=old-bid";
            String lastHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(next.getBytes(StandardCharsets.UTF_8)));
            Path file = dir.resolve("auction.log"); Files.writeString(file, firstHash + "\t" + body + "\n" + lastHash + "\t" + next + "\n");
            byte[] before = Files.readAllBytes(file);
            for (int reopen = 0; reopen < 2; reopen++) {
                AuctionBook book = new AuctionBook();
                try (LogStore store = new LogStore(dir)) {
                    for (long i = 1; i <= store.lastIndex(); i++) equal("OK", book.apply(store.get(i)).type, "Áp dụng dòng cũ");
                    equal("Khác", book.auction("P1").category(), "Phiên cũ có danh mục mặc định");
                    equal("an", book.auction("P1").leader(), "Lượt cũ vẫn giữ nguyên");
                    equal(firstHash, store.get(1).hash(), "Băm dòng CREATE cũ không đổi");
                    equal(lastHash, store.lastHash(), "Băm cuối chuỗi không đổi");
                    check(!store.get(1).fields().containsKey("category"), "Không chèn trường vào bản ghi cũ");
                }
                check(Arrays.equals(before, Files.readAllBytes(file)), "Không ghi lại nhật ký khi dựng danh mục mặc định");
            }
        });
        run("danh mục giữ nguyên qua đặt giá, gia hạn và chốt", () -> {
            AuctionBookTest t = new AuctionBookTest();
            for (String category : Auction.CATEGORIES) {
                String id = t.apply(1000, "CREATE", "user", "seller", "name", "Sản phẩm", "desc", "", "startPrice", 100,
                        "step", 10, "delayMs", 0, "durationMs", 60000, "extendMs", 30000, "category", category).get("auction");
                equal(category, t.a.auction(id).category(), "Danh mục tạo mới");
                equal("OK", t.bid(id, "an", 100, 2000, "cat-" + id).type, "Đặt giá");
                equal(category, t.a.auction(id).category(), "Giữ danh mục sau BID");
                t.apply(3000, "EXTEND", "auction", id, "ms", 120000);
                equal(category, t.a.auction(id).category(), "Giữ danh mục sau EXTEND");
                t.apply(123000, "CLOSE", "auction", id);
                equal(category, t.a.auction(id).category(), "Giữ danh mục sau CLOSE");
            }
        });
        run("lỗi thông báo không làm hỏng áp dụng, lỗi nhật ký vẫn được ném", () -> {
            AuctionBookTest t = new AuctionBookTest();
            int[] calls = {0};
            t.a.setListener((kind, before, after) -> { calls[0]++; throw new IllegalStateException("Thông báo hỏng"); });
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            PrintStream previous = System.err;
            try (PrintStream capture = new PrintStream(log, true, StandardCharsets.UTF_8)) {
                System.setErr(capture);
                String id = t.create(0);
                Message bid = t.bid(id, "an", 100, 2000, "listener-op");
                equal("OK", bid.type, "Lệnh vẫn hoàn tất");
                equal(1, t.a.auction(id).bidCount(), "Đã đổi trạng thái");
                equal(bid.toString(), t.bid(id, "an", 100, 3000, "listener-op").toString(), "Đã nhớ kết quả op");
                equal(2, calls[0], "Không thông báo lại khi gửi lại op");
                expect(IllegalStateException.class, () -> t.apply(4000, "UNKNOWN"));
                expect(NumberFormatException.class, () -> t.apply(4000, "CREATE", "user", "seller"));
            } finally { System.setErr(previous); }
            check(log.toString(StandardCharsets.UTF_8).contains("IllegalStateException"), "Có ghi log lỗi listener");
        });
        run("dựng lại đủ 25 phiên cũ của cùng người bán", () -> {
            AuctionBookTest t = new AuctionBookTest(); String last = "";
            for (int i = 0; i < 25; i++) {
                last = t.create(0);
                check(!last.isEmpty(), "CREATE trong nhật ký không bị hạn mức mới từ chối");
            }
            equal(25L, t.a.openCount("seller"), "Giữ đủ lịch sử cũ");
            equal("P25", last, "Phiên thứ 25 vẫn tồn tại");
            equal("OK", t.bid(last, "an", 100, 2000, "old-25").type, "Lượt đặt vào phiên cũ thứ 25 vẫn áp dụng được");
        });
        run("luật, gia hạn, hủy, gửi lại và phát lại nhật ký", () -> {
            AuctionBookTest t = new AuctionBookTest();
            String id = t.create(0);
            equal("OWN_AUCTION", t.bid(id, "seller", 100, 2000, "s").get("code"), "Người bán");
            equal("TOO_LOW", t.bid(id, "an", 99, 2000, "low").get("code"), "Giá đầu");
            equal("OK", t.bid(id, "an", 100, 2000, "one").type, "Lượt đầu");
            equal("ALREADY_LEADING", t.bid(id, "an", 110, 2000, "lead").get("code"), "Đang dẫn đầu");
            equal("TOO_LOW", t.bid(id, "binh", 100, 2000, "tie").get("code"), "Trùng giá");
            equal("TOO_LOW", t.bid(id, "binh", 109, 2000, "step").get("code"), "Bước giá");
            Message accepted = t.bid(id, "binh", 110, 31001, "two");
            equal("1", accepted.get("extended"), "Gia hạn trong 30 giây cuối");
            equal(91000L, t.a.auction(id).endAt(), "Cộng 30 giây");
            equal(accepted.toString(), t.bid(id, "binh", 110, 32000, "two").toString(), "Gửi lại cùng op");
            equal(2, t.a.auction(id).bidCount(), "Không tính lại");
            equal("IGNORED", t.apply(61000, "CLOSE", "auction", id).get("code"), "CLOSE cũ đến sau gia hạn");
            equal("HAS_BIDS", t.apply(62000, "CANCEL", "auction", id, "user", "seller").get("code"), "Không hủy khi có giá");
            equal("CLOSED", t.bid(id, "chi", 120, 91000, "late").get("code"), "Đúng giờ kết thúc");
            equal("OK", t.apply(91000, "CLOSE", "auction", id).type, "Chốt");
            equal(Auction.State.ENDED, t.a.auction(id).state(), "Đã kết thúc");
            String waiting = t.create(10000);
            equal("NOT_STARTED", t.bid(waiting, "an", 100, 2000, "wait").get("code"), "Chưa bắt đầu");
            equal("FORBIDDEN", t.apply(2000, "CANCEL", "auction", waiting, "user", "an").get("code"), "Không phải người bán");
            equal("OK", t.apply(2000, "CANCEL", "auction", waiting, "user", "seller").type, "Hủy phiên");
            equal("CLOSED", t.bid(waiting, "an", 100, 12000, "cancelled").get("code"), "Phiên đã hủy");
        });
    }
}
