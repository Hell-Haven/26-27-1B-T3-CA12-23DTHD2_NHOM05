package vn.nhom05.auction;

import vn.nhom05.auction.cluster.*;
import vn.nhom05.auction.tools.VerifyLog;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Chạy tiến trình thật để kiểm tra cả câu thông báo lẫn mã thoát của công cụ. */
public final class VerifyLogTest {
    private record Result(int code, String text) { }
    private static Result invoke(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp",
                System.getProperty("java.class.path"), VerifyLog.class.getName()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly(); throw new AssertionError("Công cụ kiểm tra quá thời gian");
        }
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        TestKit.check(!text.contains("Exception in thread") && !text.contains("\tat "), "Không in stack trace");
        return new Result(process.exitValue(), text);
    }
    private static Path sample() throws Exception {
        Path dir = TestKit.tempDir("verify"); LogStore.initialize(dir);
        try (LogStore store = new LogStore(dir)) {
            for (int i = 1; i <= 3; i++)
                store.append(LogEntry.create(i, 1, i, "PRIMARY", Map.of("server", "1"), store.lastHash()));
            store.force();
        }
        return dir;
    }
    public static void main(String[] args) throws Exception {
        TestKit.run("nhật ký hợp lệ có kết luận và mã thoát 0", () -> {
            Result result = invoke(sample().toString());
            TestKit.equal(0, result.code(), "mã thoát");
            TestKit.check(result.text().endsWith("KHÔNG PHÁT HIỆN SỬA ĐỔI"), "Có câu kết luận cuối");
        });
        TestKit.run("sửa một dòng báo rõ vị trí, không in stack trace", () -> {
            Path dir = sample(), file = dir.resolve("auction.log");
            List<String> lines = Files.readAllLines(file);
            lines.set(1, lines.get(1).replace("server=1", "server=9"));
            Files.writeString(file, String.join("\n", lines) + "\n");
            Result result = invoke(dir.toString());
            TestKit.check(result.code() != 0, "mã thoát khác 0");
            TestKit.check(result.text().startsWith("PHÁT HIỆN SỬA ĐỔI: " + dir + ", dòng 2:"), "Chỉ rõ thư mục và dòng hỏng");
            TestKit.check(result.text().contains("mã băm không khớp nội dung") && result.text().lines().count() == 1, "Một câu nêu nguyên nhân");
        });
        TestKit.run("tệp không đọc được có một câu và mã lỗi", () -> {
            Path dir = TestKit.tempDir("verify-missing");
            Result result = invoke(dir.toString());
            TestKit.check(result.code() != 0 && result.text().startsWith("KHÔNG ĐỌC ĐƯỢC: ")
                    && result.text().contains(dir.toString()) && result.text().lines().count() == 1, "Báo rõ tệp không đọc được");
        });
        TestKit.run("đối số sai có thông báo tiếng Việt và mã lỗi", () -> {
            Result result = invoke("--committed", "abc", sample().toString());
            TestKit.check(result.code() != 0 && result.text().startsWith("THAM SỐ KHÔNG HỢP LỆ:")
                    && result.text().lines().count() == 1, "Một câu hướng dẫn lỗi đối số");
        });
    }
}
