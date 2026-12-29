package vn.nhom05.auction.cluster;

import vn.nhom05.auction.common.Message;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/**
 * Một dòng nhật ký. Mỗi dòng chứa mã băm SHA-256 của dòng trước,
 * nên sửa, xóa hay chèn một dòng cũ sẽ làm hỏng cả chuỗi phía sau.
 *
 * Trong file: hash, index, term, ts, type, prevHash, rồi các cặp khóa=giá trị; phân cách bằng tab.
 */
public record LogEntry(long index, long term, long ts, String type, Map<String, String> fields, String prevHash, String hash) {
    public LogEntry {
        // Giữ thứ tự trường và chặn bên gọi sửa nội dung sau khi đã tính băm.
        fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
    public static final String GENESIS = "0".repeat(64);

    public static LogEntry create(long index, long term, long ts, String type, Map<String, String> fields, String prevHash) {
        return new LogEntry(index, term, ts, type, fields, prevHash, sha256(body(index, term, ts, type, fields, prevHash)));
    }

    private static String body(long index, long term, long ts, String type, Map<String, String> fields, String prevHash) {
        StringBuilder s = new StringBuilder().append(index).append('\t').append(term).append('\t').append(ts)
                .append('\t').append(type).append('\t').append(prevHash);
        fields.forEach((k, v) -> s.append('\t').append(k).append('=').append(Message.escape(v)));
        return s.toString();
    }

    public String line() { return hash + "\t" + body(index, term, ts, type, fields, prevHash); }

    /** Đọc lại một dòng và kiểm tra mã băm của chính nó. */
    public static LogEntry parse(String line) throws IOException {
        try {
            int cut = line.indexOf('\t');
            String hash = line.substring(0, cut), body = line.substring(cut + 1);
            if (!sha256(body).equals(hash)) throw new IOException("mã băm không khớp nội dung");
            String[] p = body.split("\t", -1);
            Map<String, String> fields = new LinkedHashMap<>();
            for (int i = 5; i < p.length; i++) {
                int eq = p[i].indexOf('=');
                fields.put(p[i].substring(0, eq), Message.unescape(p[i].substring(eq + 1)));
            }
            return new LogEntry(Long.parseLong(p[0]), Long.parseLong(p[1]), Long.parseLong(p[2]), p[3], fields, p[4], hash);
        } catch (RuntimeException e) { throw new IOException("dòng sai định dạng"); }
    }

    public String get(String key) { return fields.getOrDefault(key, ""); }
    public long num(String key) { return Long.parseLong(fields.get(key)); }

    private static String sha256(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
