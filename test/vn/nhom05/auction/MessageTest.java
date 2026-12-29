package vn.nhom05.auction;

import vn.nhom05.auction.common.Message;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static vn.nhom05.auction.TestKit.*;

public final class MessageTest {
    public static void main(String[] args) throws Exception {
        run("khung tin UTF-8 và ký tự thoát", () -> {
            Message m = Message.of("OK", "text", "Tiếng Việt\n\r\t\\=", "empty", "");
            m.rows.add(Message.of("", "name", "Sản phẩm").fields);
            ByteArrayOutputStream out = new ByteArrayOutputStream(); m.write(out);
            Message read = Message.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())), Message.MAX);
            equal(m.fields, read.fields, "Trường tin"); equal(m.rows, read.rows, "Dòng tin");
        });
        run("từ chối khung lỗi", () -> {
            for (int length : new int[]{-1, 0, Message.MAX_FROM_CLIENT + 1}) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(); new DataOutputStream(out).writeInt(length);
                expect(IOException.class, () -> Message.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())), Message.MAX_FROM_CLIENT));
            }
            for (String bad : new String[]{"", "\n", "BID\nbroken\n", "BID\n=value\n"})
                expect(IOException.class, () -> Message.decode(bad.getBytes(StandardCharsets.UTF_8)));
            expect(IOException.class, () -> Message.decode(new byte[]{'B', 'I', 'D', '\n', 'x', '=', (byte) 0xc3}));
        });
    }
}
