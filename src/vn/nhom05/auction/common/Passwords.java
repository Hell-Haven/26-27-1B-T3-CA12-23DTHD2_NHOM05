package vn.nhom05.auction.common;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.*;
import java.util.HexFormat;
import java.util.concurrent.Semaphore;

/** Mật khẩu không bao giờ được lưu: chỉ lưu muối ngẫu nhiên và kết quả PBKDF2. */
public final class Passwords {
    private static final int ITERATIONS = 210_000;
    private static final HexFormat HEX = HexFormat.of();
    private static final SecureRandom RANDOM = new SecureRandom();
    /** PBKDF2 cố ý chậm; giới hạn số phép tính song song để việc đăng nhập không chiếm hết CPU của đặt giá. */
    private static final Semaphore SLOTS = new Semaphore(Math.max(1, Runtime.getRuntime().availableProcessors() / 2));

    private Passwords() {}

    public static String newSalt() {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return HEX.formatHex(salt);
    }

    public static String hash(String password, String salt) {
        SLOTS.acquireUninterruptibly();
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), HEX.parseHex(salt), ITERATIONS, 256);
            return HEX.formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
        finally { SLOTS.release(); }
    }

    public static boolean matches(String password, String salt, String expected) {
        return MessageDigest.isEqual(HEX.parseHex(hash(password, salt)), HEX.parseHex(expected));
    }
}
