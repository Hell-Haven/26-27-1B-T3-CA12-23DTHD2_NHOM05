package vn.nhom05.auction;

import vn.nhom05.auction.cluster.*;
import vn.nhom05.auction.tools.VerifyLog;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public final class LogStoreTest {
    private static Path sample() throws Exception {
        Path dir = TestKit.tempDir("log");
        LogStore.initialize(dir);
        try (LogStore s = new LogStore(dir)) {
            for (int i = 1; i <= 4; i++) s.append(LogEntry.create(i, 1, i, "PRIMARY", Map.of("server", "1"), s.lastHash()));
            s.force();
        }
        return dir;
    }
    public static void main(String[] args) throws Exception {
        TestKit.run("force thực sự gọi xuống FileChannel", () -> {
            Path dir = TestKit.tempDir("force"); LogStore.initialize(dir);
            try (LogStore store = new LogStore(dir)) {
                TestKit.ForceChannel channel = TestKit.recordForces(store);
                store.append(LogEntry.create(1, 1, 1, "PRIMARY", Map.of("server", "1"), store.lastHash()));
                TestKit.equal(0, channel.forces, "append chưa tự nhận là bền vững");
                store.force(); TestKit.equal(1, channel.forces, "force đi qua ranh giới FileChannel");
            }
        });
        TestKit.run("nạp lại và cắt đuôi", () -> {
            Path dir = sample();
            try (LogStore s = new LogStore(dir)) {
                TestKit.equal(4L, s.lastIndex(), "số dòng");
                s.truncateFrom(3); s.force();
                s.append(LogEntry.create(3, 2, 5, "PRIMARY", Map.of("server", "2"), s.lastHash())); s.force();
            }
            try (LogStore s = new LogStore(dir)) { TestKit.equal(3L, s.lastIndex(), "đuôi mới"); TestKit.equal(2L, s.termAt(3), "nhiệm kỳ"); }
        });
        TestKit.run("bỏ dòng cuối dở dang", () -> {
            Path dir = sample(); Path log = dir.resolve("auction.log"); long size = Files.size(log);
            Files.writeString(log, "dòng ghi dở", StandardOpenOption.APPEND);
            try (LogStore s = new LogStore(dir)) { TestKit.equal(4L, s.lastIndex(), "giữ dòng đầy đủ"); }
            TestKit.equal(size, Files.size(log), "đã bỏ phần dở");
        });
        for (String kind : List.of("sửa", "xóa", "chèn")) TestKit.run("phát hiện " + kind + " dòng cũ", () -> {
            Path dir = sample(); Path log = dir.resolve("auction.log"); List<String> lines = Files.readAllLines(log);
            switch (kind) {
                case "sửa" -> lines.set(1, lines.get(1).replace("server=1", "server=9"));
                case "xóa" -> lines.remove(1);
                case "chèn" -> lines.add(1, lines.getFirst());
            }
            Files.writeString(log, String.join("\n", lines) + "\n");
            IOException e = TestKit.expect(IOException.class, () -> { try (LogStore ignored = new LogStore(dir)) { } });
            TestKit.check(e.getMessage().contains("dòng 2"), "chỉ rõ dòng hỏng đầu tiên");
        });
        TestKit.run("khóa thư mục và giải phóng khóa khi nạp lỗi", () -> {
            Path dir = sample();
            try (LogStore s = new LogStore(dir)) { TestKit.expect(IOException.class, () -> new LogStore(dir)); }
            Files.writeString(dir.resolve("vote.properties"), "sai");
            TestKit.expect(Exception.class, () -> new LogStore(dir));
            Files.delete(dir.resolve("vote.properties"));
            TestKit.expect(IOException.class, () -> LogStore.initialize(dir));
            Files.writeString(dir.resolve("vote.properties"), "term=1\nvotedFor=1\nvoter=true\n");
            try (LogStore s = new LogStore(dir)) { TestKit.equal(4L, s.lastIndex(), "khóa đã nhả"); }
        });
        TestKit.run("nội dung dòng bất biến", () -> {
            Map<String, String> fields = new LinkedHashMap<>(); fields.put("server", "1");
            LogEntry e = LogEntry.create(1, 1, 1, "PRIMARY", fields, LogEntry.GENESIS);
            fields.put("server", "2"); TestKit.equal(e, LogEntry.parse(e.line()), "băm vẫn đúng");
        });
        TestKit.run("mất file nhật ký không giữ quyền bỏ phiếu", () -> {
            Path dir = sample();
            Files.writeString(dir.resolve("vote.properties"), "term=3\nvotedFor=2\nvoter=true\n");
            Files.delete(dir.resolve("auction.log"));
            try (LogStore s = new LogStore(dir)) { TestKit.equal(0L, s.lastIndex(), "nhật ký trống"); }
            Properties vote = new Properties();
            try (var in = Files.newBufferedReader(dir.resolve("vote.properties"))) { vote.load(in); }
            TestKit.equal("false", vote.getProperty("voter"), "quyền bỏ phiếu đã hạ bền vững");
        });
        TestKit.run("VerifyLog chỉ đọc khi thư mục đang khóa", () -> {
            Path dir = sample(); Path log = dir.resolve("auction.log");
            try (LogStore s = new LogStore(dir)) {
                Files.writeString(log, "phần cuối ghi dở", StandardOpenOption.APPEND);
                byte[] before = Files.readAllBytes(log);
                TestKit.equal(4, VerifyLog.read(dir).size(), "đọc được dòng đầy đủ");
                TestKit.check(Arrays.equals(before, Files.readAllBytes(log)), "công cụ không sửa file");
            }
            List<String> lines = Files.readAllLines(log);
            Files.writeString(log, lines.getFirst() + "\n" + lines.get(2) + "\n");
            IOException e = TestKit.expect(IOException.class, () -> VerifyLog.read(dir));
            TestKit.check(e.getMessage().contains("dòng 2"), "công cụ chỉ ra dòng hỏng");
        });
        TestKit.run("--committed cần đa số có đủ số dòng", () -> {
            Path a = sample(), b = sample(), c = sample();
            TestKit.expect(IOException.class, () -> VerifyLog.verify(new String[]{"--committed", "10", a.toString(), b.toString(), c.toString()}));
            Files.writeString(b.resolve("auction.log"), ""); Files.writeString(c.resolve("auction.log"), "");
            TestKit.expect(IOException.class, () -> VerifyLog.verify(new String[]{"--committed", "4", a.toString(), b.toString(), c.toString()}));
            Files.copy(a.resolve("auction.log"), b.resolve("auction.log"), StandardCopyOption.REPLACE_EXISTING);
            VerifyLog.verify(new String[]{"--committed", "4", a.toString(), b.toString(), c.toString()});
        });
    }
}
