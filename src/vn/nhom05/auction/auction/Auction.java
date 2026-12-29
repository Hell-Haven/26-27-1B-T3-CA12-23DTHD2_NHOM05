package vn.nhom05.auction.auction;

import java.util.List;

/**
 * Trạng thái một phiên, không thay đổi sau khi tạo: mỗi lượt đặt giá sinh ra một bản mới.
 * Nhờ vậy nhiều luồng đọc cùng lúc không bao giờ thấy trạng thái dở dang.
 *
 * @param version số thứ tự dòng nhật ký gần nhất làm phiên thay đổi; client bỏ qua gói có version cũ hơn
 */
public record Auction(String id, String name, String description, String seller, long startPrice, long step,
                      long startAt, long endAt, long extendMs, long price, String leader, int bidCount,
                      State state, long version, String category) {
    public static final String DEFAULT_CATEGORY = "Khác";
    public static final List<String> CATEGORIES = List.of("Đồ công nghệ", "Đồng hồ & Trang sức", "Nghệ thuật & Sưu tầm", "Tài sản & Biển số", DEFAULT_CATEGORY);
    public enum State { RUNNING, ENDED, CANCELLED }

    public Auction {
        if (category == null || category.isEmpty()) category = DEFAULT_CATEGORY;
    }

    /** Giữ cách khởi tạo cũ cho các nơi không cần phân loại. */
    public Auction(String id, String name, String description, String seller, long startPrice, long step,
                   long startAt, long endAt, long extendMs, long price, String leader, int bidCount, State state, long version) {
        this(id, name, description, seller, startPrice, step, startAt, endAt, extendMs, price, leader, bidCount, state, version, DEFAULT_CATEGORY);
    }

    public long minimumBid() { return bidCount == 0 ? startPrice : price + step; }

    Auction withBid(String user, long amount, long newEndAt, long version) {
        return new Auction(id, name, description, seller, startPrice, step, startAt, newEndAt, extendMs, amount, user, bidCount + 1, state, version, category);
    }

    Auction withState(State newState, long version) {
        return new Auction(id, name, description, seller, startPrice, step, startAt, endAt, extendMs, price, leader, bidCount, newState, version, category);
    }

    Auction withEndAt(long newEndAt, long version) {
        return new Auction(id, name, description, seller, startPrice, step, startAt, newEndAt, extendMs, price, leader, bidCount, state, version, category);
    }
}
