package vn.nhom05.auction.common;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Một gói tin của giao thức tự thiết kế.
 *
 * Trên đường truyền: 4 byte độ dài (big-endian) + phần thân UTF-8.
 * Phần thân: dòng đầu là loại gói, các dòng sau là khóa=giá trị.
 * Danh sách: mỗi dòng "-" bắt đầu một bản ghi mới.
 */
public final class Message {
    /** Client không có lý do gửi gói lớn: chặn sớm để không ai làm cạn bộ nhớ server. */
    public static final int MAX_FROM_CLIENT = 16 * 1024;
    public static final int MAX = 16 * 1024 * 1024;

    public final String type;
    public final Map<String, String> fields = new LinkedHashMap<>();
    public final List<Map<String, String>> rows = new ArrayList<>();

    public Message(String type) { this.type = type; }

    /** Message.of("BID", "auction", id, "amount", 1000) */
    public static Message of(String type, Object... pairs) {
        Message m = new Message(type);
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    public static Message error(String code, String text) { return of("ERR", "code", code, "text", text); }

    public Message put(String key, Object value) {
        fields.put(key, value == null ? "" : value.toString());
        return this;
    }

    public String get(String key) { return fields.getOrDefault(key, ""); }

    public long num(String key) {
        try { return Long.parseLong(get(key)); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Giá trị \"" + key + "\" phải là số nguyên"); }
    }

    public boolean isError() { return type.equals("ERR"); }

    @Override public String toString() { return type + fields + (rows.isEmpty() ? "" : " +" + rows.size() + " dòng"); }

    // ---- Mã hóa ----

    public byte[] encode() {
        StringBuilder out = new StringBuilder(type).append('\n');
        writeFields(out, fields);
        for (Map<String, String> row : rows) { out.append("-\n"); writeFields(out, row); }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static Message decode(byte[] body) throws IOException {
        String[] lines = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString().split("\n");
        if (lines.length == 0 || lines[0].isBlank()) throw new IOException("Gói tin thiếu loại");
        Message m = new Message(lines[0]);
        Map<String, String> target = m.fields;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].equals("-")) { target = new LinkedHashMap<>(); m.rows.add(target); continue; }
            int eq = lines[i].indexOf('=');
            if (eq < 1) throw new IOException("Dòng sai định dạng trong gói " + m.type);
            target.put(lines[i].substring(0, eq), unescape(lines[i].substring(eq + 1)));
        }
        return m;
    }

    private static void writeFields(StringBuilder out, Map<String, String> fields) {
        fields.forEach((k, v) -> out.append(k).append('=').append(escape(v)).append('\n'));
    }

    /** Xuống dòng và tab là ký tự phân cách nên phải thay bằng ký hiệu khác. */
    public static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    public static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 == s.length()) { out.append(c); continue; }
            char next = s.charAt(++i);
            out.append(switch (next) { case 'n' -> '\n'; case 'r' -> '\r'; case 't' -> '\t'; default -> next; });
        }
        return out.toString();
    }

    // ---- Đọc/ghi trên Socket ----

    public void write(OutputStream out) throws IOException {
        byte[] body = encode();
        byte[] frame = new byte[body.length + 4];
        frame[0] = (byte) (body.length >>> 24);
        frame[1] = (byte) (body.length >>> 16);
        frame[2] = (byte) (body.length >>> 8);
        frame[3] = (byte) body.length;
        System.arraycopy(body, 0, frame, 4, body.length);
        out.write(frame);
        out.flush();
    }

    public static Message read(DataInputStream in, int max) throws IOException {
        int length = in.readInt();
        if (length < 1 || length > max) throw new IOException("Độ dài gói không hợp lệ: " + length);
        byte[] body = new byte[length];
        in.readFully(body); // TCP là luồng byte: một gói có thể đến thành nhiều mảnh
        return decode(body);
    }
}
