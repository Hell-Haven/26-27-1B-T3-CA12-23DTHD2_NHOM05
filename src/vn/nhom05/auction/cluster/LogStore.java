package vn.nhom05.auction.cluster;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Nhật ký trên đĩa của một server (auction.log) và trạng thái bầu chọn (vote.properties).
 * Mỗi server có thư mục riêng, không dùng chung cơ sở dữ liệu.
 * Mọi hàm trừ force() được gọi khi đang giữ khóa của ReplicaNode.
 */
public final class LogStore implements Closeable {
    private final Path dir;
    private final FileChannel file;
    private final FileLock lock;
    private final List<LogEntry> entries = new ArrayList<>();
    private final List<Long> offsets = new ArrayList<>(); // vị trí bắt đầu của từng dòng trong file
    private long end;
    private final Object forceLock = new Object();
    private volatile long written, forced; // số lần ghi và số lần đã nằm chắc trên đĩa

    long term, votedFor;
    /** false khi server mất dữ liệu và đang chép lại: chưa được bỏ phiếu. */
    boolean voter;

    public LogStore(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir);
        boolean missingLog = !Files.exists(dir.resolve("auction.log"));
        file = FileChannel.open(dir.resolve("auction.log"), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock l = null;
        try { l = file.tryLock(Long.MAX_VALUE - 1, 1, false); }
        catch (OverlappingFileLockException ignored) { }
        catch (IOException e) { file.close(); throw e; }
        if (l == null) { file.close(); throw new IOException("Thư mục " + dir + " đang được server khác sử dụng"); }
        lock = l;
        try {
            loadVote(); loadEntries();
            // Còn phiếu nhưng mất file nhật ký: không được dùng phiếu cũ để bầu một chủ thiếu dữ liệu.
            if (missingLog && voter && term > 0) saveVote(term, votedFor, false);
        }
        catch (IOException | RuntimeException e) { close(); throw e; }
    }

    /** Đánh dấu server thuộc một cụm mới tinh. Không gọi khi chỉ một server bị mất dữ liệu. */
    public static void initialize(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path log = dir.resolve("auction.log");
        if (Files.exists(log) && Files.size(log) > 0) throw new IOException("Không được --init khi nhật ký không rỗng: " + log);
        if (!Files.exists(dir.resolve("vote.properties"))) writeVote(dir, 0, 0, true);
    }

    private void loadVote() throws IOException {
        Path f = dir.resolve("vote.properties");
        if (!Files.exists(f)) {
            if (file.size() > 0) throw new IOException("Có nhật ký nhưng thiếu " + f + "; không thể khởi động an toàn");
            return;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f)) { p.load(r); }
        term = Long.parseLong(p.getProperty("term"));
        votedFor = Long.parseLong(p.getProperty("votedFor"));
        voter = Boolean.parseBoolean(p.getProperty("voter"));
    }

    private void loadEntries() throws IOException {
        byte[] data = Files.readAllBytes(dir.resolve("auction.log"));
        int start = 0;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != '\n') continue;
            LogEntry e;
            long expected = entries.size() + 1;
            try {
                e = LogEntry.parse(new String(data, start, i - start, StandardCharsets.UTF_8));
                if (e.index() != expected || !e.prevHash().equals(lastHash())) throw new IOException("chuỗi băm bị đứt");
            } catch (IOException x) {
                close();
                throw new IOException("Nhật ký " + dir.resolve("auction.log") + " bị sửa hoặc hỏng ở dòng " + expected + ": " + x.getMessage());
            }
            entries.add(e);
            offsets.add((long) start);
            start = i + 1;
        }
        // Dòng cuối không có ký tự xuống dòng: mất điện khi đang ghi. Dòng đó chưa từng được xác nhận nên bỏ được.
        end = start;
        if (end < data.length) { file.truncate(end); file.force(true); }
    }

    public long lastIndex() { return entries.size(); }
    public long termAt(long index) { return index == 0 ? 0 : get(index).term(); }
    public long lastTs() { return entries.isEmpty() ? 0 : get(lastIndex()).ts(); }
    public String lastHash() { return entries.isEmpty() ? LogEntry.GENESIS : get(lastIndex()).hash(); }
    public LogEntry get(long index) { return entries.get((int) index - 1); }

    /** Ghi vào file nhưng chưa chắc đã nằm trên đĩa; gọi force() trước khi xác nhận. */
    public void append(LogEntry e) throws IOException {
        if (e.index() != lastIndex() + 1 || !e.prevHash().equals(lastHash())) throw new IOException("Dòng " + e.index() + " không nối tiếp nhật ký");
        ByteBuffer buffer = ByteBuffer.wrap((e.line() + "\n").getBytes(StandardCharsets.UTF_8));
        long at = end;
        while (buffer.hasRemaining()) at += file.write(buffer, at);
        entries.add(e);
        offsets.add(end);
        end = at;
        written++;
    }

    /** Bỏ các dòng CHƯA xác nhận khác với Server chủ mới. */
    public void truncateFrom(long index) throws IOException {
        end = offsets.get((int) index - 1);
        file.truncate(end);
        written++;
        entries.subList((int) index - 1, entries.size()).clear();
        offsets.subList((int) index - 1, offsets.size()).clear();
    }

    /** Ép dữ liệu xuống đĩa. Khi hàm này trả về, mọi dòng ghi trước đó đã an toàn. */
    public void force() throws IOException {
        synchronized (forceLock) {
            long upTo = written;
            if (forced >= upTo) return;
            file.force(false);
            forced = upTo;
        }
    }

    public void saveVote(long term, long votedFor, boolean voter) throws IOException {
        writeVote(dir, term, votedFor, voter);
        this.term = term; this.votedFor = votedFor; this.voter = voter;
    }

    private static void writeVote(Path dir, long term, long votedFor, boolean voter) throws IOException {
        Path tmp = dir.resolve("vote.tmp");
        try (FileChannel c = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer data = ByteBuffer.wrap(("term=" + term + "\nvotedFor=" + votedFor + "\nvoter=" + voter + "\n").getBytes(StandardCharsets.US_ASCII));
            while (data.hasRemaining()) c.write(data);
            c.force(true);
        }
        Files.move(tmp, dir.resolve("vote.properties"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        byte[] expected = ("term=" + term + "\nvotedFor=" + votedFor + "\nvoter=" + voter + "\n").getBytes(StandardCharsets.US_ASCII);
        if (!Arrays.equals(expected, Files.readAllBytes(dir.resolve("vote.properties")))) throw new IOException("Đọc lại phiếu sau đổi tên không khớp");
        // Windows/JDK không cho force kênh thư mục. Đọc lại kiểm tra được nội dung nhưng không chứng minh
        // phép đổi tên đã bền qua mất điện; giới hạn này cần cơ chế ghi phiếu nối tiếp nếu dùng thực tế.
        try (FileChannel directory = FileChannel.open(dir, StandardOpenOption.READ)) { directory.force(true); }
        catch (AccessDeniedException | UnsupportedOperationException ignored) { /* Không hỗ trợ trên Windows. */ }
    }

    @Override public void close() throws IOException {
        if (file.isOpen()) { lock.release(); file.close(); }
    }
}
