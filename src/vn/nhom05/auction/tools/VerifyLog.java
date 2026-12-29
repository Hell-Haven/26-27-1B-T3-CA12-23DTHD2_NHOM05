package vn.nhom05.auction.tools;

import vn.nhom05.auction.cluster.LogEntry;
import vn.nhom05.auction.auction.AuctionBook;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Đọc bản chụp byte, không mở LogStore vì công cụ không được khóa hoặc cắt file đang chạy. */
public final class VerifyLog {
    private VerifyLog() { }
    private static final class DamagedLogException extends IOException {
        DamagedLogException(Path directory, long line, String reason) {
            super("PHÁT HIỆN SỬA ĐỔI: " + directory + ", dòng " + line + ": " + reason);
        }
    }
    public static List<LogEntry> read(Path directory) throws IOException {
        Path file = directory.resolve("auction.log");
        byte[] data = Files.readAllBytes(file);
        List<LogEntry> result = new ArrayList<>();
        String previous = LogEntry.GENESIS;
        int start = 0;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != '\n') continue;
            long line = result.size() + 1L;
            try {
                LogEntry entry = LogEntry.parse(new String(data, start, i - start, StandardCharsets.UTF_8));
                if (entry.index() != line || !entry.prevHash().equals(previous)) throw new IOException("chuỗi băm hoặc số thứ tự không khớp");
                result.add(entry); previous = entry.hash();
            } catch (IOException e) { throw new DamagedLogException(directory, line, e.getMessage()); }
            start = i + 1;
        }
        return List.copyOf(result);
    }
    public static void main(String[] args) {
        try { verify(args); }
        catch (DamagedLogException e) { System.out.println(e.getMessage()); System.exit(1); }
        catch (FileSystemException e) {
            String reason = e instanceof NoSuchFileException ? "không tìm thấy tệp nhật ký"
                    : e instanceof AccessDeniedException ? "không có quyền đọc tệp nhật ký" : "không thể đọc tệp nhật ký";
            System.out.println("KHÔNG ĐỌC ĐƯỢC: " + e.getFile() + ": " + reason); System.exit(1);
        }
        catch (NumberFormatException e) { System.out.println("THAM SỐ KHÔNG HỢP LỆ: chỉ số xác nhận phải là số nguyên"); System.exit(1); }
        catch (IllegalArgumentException e) { System.out.println("THAM SỐ KHÔNG HỢP LỆ: " + e.getMessage()); System.exit(1); }
        catch (IOException e) { System.out.println("KHÔNG THỂ XÁC NHẬN: " + e.getMessage()); System.exit(1); }
        catch (RuntimeException e) { System.out.println("KHÔNG THỂ KIỂM TRA: nội dung nhật ký không hợp lệ"); System.exit(1); }
    }

    public static void verify(String[] args) throws IOException {
        if (args.length == 0) throw new IllegalArgumentException("Cách dùng: VerifyLog [--auction P123] [--committed N] <data/server1> <data/server2> ...");
        String auction = "";
        long committed = -1;
        List<Path> paths = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--auction")) {
                if (++i == args.length) throw new IllegalArgumentException("Thiếu mã phiên sau --auction");
                auction = args[i];
            } else if (args[i].equals("--committed")) {
                if (++i == args.length) throw new IllegalArgumentException("Thiếu chỉ số sau --committed");
                committed = Long.parseLong(args[i]);
                if (committed < 0) throw new IllegalArgumentException("Chỉ số xác nhận không được âm");
            } else paths.add(Path.of(args[i]));
        }
        if (paths.isEmpty()) throw new IllegalArgumentException("Thiếu thư mục dữ liệu");
        List<List<LogEntry>> logs = new ArrayList<>();
        for (Path path : paths) {
            List<LogEntry> entries = read(path); logs.add(entries);
            System.out.println(path + ": chuỗi băm hợp lệ, " + entries.size() + " dòng đầy đủ");
            if (!auction.isEmpty()) {
                AuctionBook book = new AuctionBook();
                for (LogEntry e : entries) if (!e.type().equals("PRIMARY") && (committed < 0 || e.index() <= committed)) book.apply(e);
                for (AuctionBook.Bid bid : book.bids(auction, Integer.MAX_VALUE))
                    System.out.printf("  phiên=%s dòng=%d người=%s giá=%d thời gian=%d%n", auction, bid.index(), safe(bid.user()), bid.amount(), bid.ts());
            }
        }
        if (committed >= 0) {
            long target = committed;
            long copies = logs.stream().filter(log -> log.size() >= target).count();
            if (copies < logs.size() / 2 + 1) throw new IOException("Không đủ đa số bản sao có " + committed + " dòng đã xác nhận: chỉ có " + copies + "/" + logs.size());
        }
        for (int a = 0; a < logs.size(); a++) for (int b = a + 1; b < logs.size(); b++) {
            List<LogEntry> left = logs.get(a), right = logs.get(b);
            int common = 0, limit = Math.min(left.size(), right.size());
            while (common < limit && left.get(common).hash().equals(right.get(common).hash())) common++;
            System.out.printf("%s / %s: giống nhau %d dòng đầu%n", paths.get(a), paths.get(b), common);
            if (committed >= 0) {
                if (common < Math.min(committed, limit)) throw new IOException("Khác nhau trong phần đã xác nhận tại dòng " + (common + 1));
                if (limit < committed) System.out.println("  Một bản sao đang thiếu phần đã xác nhận, mới có " + limit + "/" + committed + " dòng.");
            }
            if (common < limit) System.out.println("  KHÁC từ dòng " + (common + 1) + "; cần đối chiếu commitIndex của cụm trước khi kết luận mất dữ liệu đã xác nhận.");
            else if (left.size() != right.size()) System.out.println("  Độ dài phần đuôi khác nhau.");
        }
        System.out.println("Giới hạn: auction.log không lưu commitIndex; đuôi khác nhau có thể chưa xác nhận. Dùng --committed N lấy từ STATUS của Server chủ để kiểm tra phần chung đã xác nhận.");
        System.out.println("Bỏ qua dòng cuối chưa có xuống dòng; không thể phát hiện cắt đuôi đầy đủ hoặc viết lại toàn bộ chuỗi nếu không có bản sao tin cậy. Khi server đang cắt/ghi file, hãy chạy lại để có bản chụp ổn định.");
        if (!auction.isEmpty()) System.out.println("Lịch sử trên đã lọc lệnh bị từ chối và trùng op khi dựng lại sổ, nhưng có thể chứa phần đuôi chưa xác nhận; đối chiếu HISTORY của cụm để biết phần đã áp dụng.");
        System.out.println("KHÔNG PHÁT HIỆN SỬA ĐỔI");
    }
    private static String safe(String value) { return value.replace('\n', ' ').replace('\r', ' ').replace('\t', ' '); }
}
