# Thiết kế: Hệ thống Đấu giá Trực tuyến Phân tán (Java thuần)

Nhóm 05, môn Lập trình mạng. Chỉ dùng JDK 21: không framework, không thư viện ngoài, không cơ sở dữ liệu.

## 1. Tổng quan

- 3 Auction Server ngang hàng. Client nối vào server nào cũng được, bằng `SSLSocket` và giao thức tự thiết kế.
- Đồng bộ theo mô hình **Primary – Backup**. Server chủ do đa số bầu ra (thuật toán Raft).
- Lệnh ghi gửi tới Server phụ được chuyển sang Server chủ. Server chủ xếp thứ tự, ghi nhật ký, chép sang Server phụ, có đa số (2/3) mới trả lời client.
- Sau `OK` chuyển tiếp, Server phụ hỏi mốc commit của Server chủ rồi chờ sổ cục bộ bắt kịp tối đa 2 giây trước khi trả client. Hết hạn vẫn trả `OK` vì lệnh đã được xác nhận. `LOGIN` chưa thấy tài khoản cũng đồng bộ một lần trước khi kết luận; server chưa bắt kịp lần đầu trả `RETRY`, không tính là sai mật khẩu.
- Mỗi server có nhật ký riêng `data/serverN/auction.log`. Toàn bộ trạng thái được dựng lại từ nhật ký.
- Một server chết: hệ thống vẫn chạy. Hai server chết: server còn lại chỉ cho xem, từ chối đặt giá (đúng đắn quan trọng hơn sẵn sàng).

| Gói mã nguồn | Nội dung |
|---|---|
| `common` | `Message` (gói tin), `Tls`, `Config`, `Passwords` |
| `cluster` | `LogEntry`, `LogStore`, `PeerLink`, `ReplicaNode` (heartbeat, bầu chọn, nhân bản) |
| `auction` | `Auction`, `AuctionBook` (luật, trạng thái), `AuctionService` (khóa từng phiên, đồng hồ) |
| `server` | `AuctionServer` (main), `ClientServer`, `ClientSession`, `PriceMulticast` |
| `client` | `AuctionClient` (thư viện mạng), `ui` (Swing), `MonitorApp`, `PriceBoardApp` |
| `tools` | `LoadTest`, `VerifyLog` |

## 2. Các bất biến không được phá vỡ

1. Client chỉ nhận "OK" khi lượt đặt giá đã nằm trên đĩa của Server chủ và của đa số server.
2. Lượt đã xác nhận không bao giờ mất khi một server bất kỳ chết.
3. `AuctionBook.apply()` là nơi duy nhất đổi trạng thái, chỉ phụ thuộc nhật ký (không đồng hồ, không ngẫu nhiên).
4. Một phiên có đúng một kết quả trên mọi server; giá luôn tăng.
5. Gửi lại cùng mã lệnh `op` không bao giờ bị tính hai lần.
6. Người đặt giá là người đã đăng nhập trên kết nối, không lấy từ nội dung gói tin.
7. Mật khẩu không xuất hiện trong nhật ký, log màn hình hay lỗi.

## 3. Giao thức Client – Server

Khung: 4 byte độ dài + thân UTF-8. Xem `common/Message.java`. Tối đa 16 KB từ client.
Mỗi yêu cầu có `rid` (mã gói, server trả lại nguyên vẹn nếu hợp lệ). `rid` và `op` tối đa 64 ký tự. `REGISTER`, `BID`, `CREATE`, `CANCEL` bắt buộc có `op` (UUID, giữ nguyên khi gửi lại); thiếu hoặc quá dài trả `BAD_REQUEST`. Với `rid` quá dài, gói lỗi không phản chiếu lại mã không hợp lệ.
Trả lời: `OK` hoặc `ERR code text`. **`ERR code=RETRY`** nghĩa là chưa chắc lệnh đã được ghi: gửi lại với **cùng `op`**.

| Lệnh | Trường | Trả lời |
|---|---|---|
| `PING` | | `PONG`. Gửi mỗi 5 giây; server ngắt sau 20 giây im lặng |
| `REGISTER` | user, password, op | OK (gửi lại cùng `op` trả kết quả cũ). Tên `[a-z0-9_]{2,20}`, mật khẩu 8–100 ký tự |
| `LOGIN` | user, password | OK user role (`USER`/`ADMIN`) |
| `LIST` | | dòng: các trường của tối đa 300 phiên (dưới) |
| `WATCH` | auction (hoặc `*`) | trường của phiên + desc, startPrice; dòng: 50 lượt mới nhất (user, amount, ts, index). `*` trả như `LIST` |
| `UNWATCH` | auction | OK |
| `HISTORY` | auction | tối đa 5000 lượt, mới trước |
| `BID` | auction, amount, op | OK auction amount index extended |
| `CREATE` | name, desc, category, startPrice, step, durationSec, delaySec, op | OK auction |
| `CANCEL` | auction, op | OK |
| `STATUS` | (chỉ ADMIN) | server role term primary lastIndex commitIndex voter clients uptimeMs auctions; dòng (chỉ ở Server chủ): id online lag latencyMs |

Trường của phiên trong LIST, WATCH và UPDATE: `id name category seller price step minBid leader bids state remainMs startsInMs extendMs version`.
`category` nhận đúng một trong: `Đồ công nghệ`, `Đồng hồ & Trang sức`, `Nghệ thuật & Sưu tầm`, `Tài sản & Biển số`, `Khác`. CREATE thiếu hoặc rỗng dùng `Khác`; giá trị khác bị `BAD_REQUEST`. Nhật ký cũ thiếu category được dựng lại thành `Khác`, không ghi lại hay đổi chuỗi băm của các dòng cũ. BID, gia hạn, kết thúc và hủy giữ nguyên danh mục.
`state`: `WAITING`, `RUNNING`, `ENDED`, `CANCELLED`. Tiền là số nguyên đồng.

Server tự đẩy (không có `rid`):

| Gói | Khi nào |
|---|---|
| `UPDATE` + trường của phiên + `kind` (NEW/BID/EXTENDED/ENDED/CANCELLED) | phiên đang theo dõi thay đổi |
| `OUTBID` id name price winner version | bạn vừa bị vượt giá |
| `WON` / `LOST` id name price winner version | phiên bạn tham gia kết thúc; gửi lại sau LOGIN nếu kết thúc trong 24 giờ |
| `CLUSTER` server primary role | lúc vừa kết nối và khi đổi Server chủ (`primary=0`: chưa có) |

Client phải **bỏ qua dữ liệu có `version` nhỏ hơn** bản đang giữ. Thời gian đếm ngược tính từ `remainMs` bằng `System.nanoTime()`, không dùng giờ máy client; về 0 thì hiện "Đang chốt kết quả…" cho tới khi nhận `ENDED`.

Lỗi thường gặp: `TOO_LOW` (kèm minBid), `ALREADY_LEADING`, `OWN_AUCTION`, `CLOSED`, `NOT_STARTED`, `BAD_LOGIN`, `LOCKED`, `LOGIN_REQUIRED`, `FORBIDDEN`, `BAD_REQUEST`, `NOT_FOUND`.

## 4. Thư viện `client/AuctionClient` (hợp đồng dùng chung)

```java
public final class AuctionClient implements AutoCloseable {
    public interface Listener {                       // gọi từ luồng mạng; giao diện tự chuyển sang luồng Swing
        default void onMessage(Message push) {}       // UPDATE, OUTBID, WON, LOST, CLUSTER
        default void onConnection(boolean online, Config.Node server) {}  // sau khi đăng nhập lại và theo dõi lại xong
    }
    public static final class ServerException extends Exception { public final String code; public final Message reply; }

    public AuctionClient(Config config, Tls tls, int preferredServer, Listener listener); // 0 = chọn ngẫu nhiên
    public void start();                              // luồng nền: kết nối, tự nối sang server khác khi mất mạng
    public void login(String user, String password) throws ServerException, IOException;
    public void register(String user, String password) throws ServerException, IOException;
    public Message request(Message m) throws ServerException, IOException;   // lệnh đọc, chờ tối đa 8 giây
    public Message command(Message m) throws ServerException, IOException;   // lệnh ghi: tự gắn op, gửi lại CÙNG op khi RETRY/mất mạng, tối đa 30 giây
    public Message watch(String auctionId) throws ServerException, IOException;   // nhớ lại để theo dõi lại sau khi nối lại
    public void unwatch(String auctionId);
    public String user(); public String role(); public Config.Node server(); public boolean online();
}
```

Tạo cấu hình: `Config.load(Path.of("config/client.properties"))`, `Tls.forClient(Path.of("config/server.crt"))`.

## 5. Giao diện dùng chung `client/ui/Theme`

```java
public final class Theme {
    public static final Color PRIMARY, PRIMARY_DARK, BACKGROUND, SURFACE, TEXT, MUTED, LINE, DANGER, WARNING, SUCCESS;
    public static void install();                       // gọi đầu tiên trong main()
    public static JButton primaryButton(String text);
    public static JButton button(String text);
    public static Font font(int style, float size);
    public static Border card();
    public static String money(long amount);            // "2.500.000 đ"
    public static String duration(long ms);             // "02:15:09" hoặc "3 ngày 04:12"
}
```

Nền sáng, màu chính xanh ngọc `#0B6B5D`, cam khi còn dưới 1 phút, đỏ khi bị vượt giá. Chữ Segoe UI. Không chặn luồng Swing bằng lệnh mạng (dùng `SwingWorker`).

## 6. Cấu hình

`config/cluster.properties` (bí mật, chỉ ở server): `server.1=127.0.0.1:7001:7101` (host:cổng client:cổng nội bộ), `server.2=…7002:7102`, `server.3=…7003:7103`, `keystore.password`, `admin.password`, `extendSeconds=30`, `multicast=230.5.5.5:7400`, `demo=true`.
`config/cluster.p12`: khóa RSA 2048 tự ký, alias `cluster`. `config/server.crt`: chứng chỉ công khai cho client.
`config/client.properties`: các dòng `server.N=host:cổngClient` và `multicast`.

`cluster.properties` có thể đặt `maxConnectionsPerIp` (số nguyên dương, mặc định 500) để điều chỉnh số kết nối/IP/server, ví dụ khi chạy LoadTest lớn trên một máy.

Chạy server: `java -cp build/classes vn.nhom05.auction.server.AuctionServer <số> <config> <data> [--init]`.
`--init` chỉ dùng cho **cụm mới tinh** (tạo quyền bỏ phiếu). Một server mất thư mục dữ liệu thì khởi động KHÔNG có `--init`: nó chép lại từ Server chủ rồi mới được bỏ phiếu.

## 7. UDP Multicast

Server chủ phát gói `PRICE` (id name price leader bids state remainMs startsInMs version) mỗi khi giá đổi và mỗi giây một lần. Gói có chữ ký RSA; mở bằng `PriceMulticast.open(...)`, tham gia nhóm bằng `PriceMulticast.join(config)`. Chỉ để hiển thị.

## 8. Phân công theo gợi ý của giảng viên

1. Auction Server và giao thức Client – Server: `common`, `server`
2. Đồng bộ và đồng thuận: `cluster`
3. Quản lý phiên, đồng hồ, người thắng: `auction`
4. Client Swing, giám sát, kiểm thử tải: `client`, `tools`

## 9. Giới hạn đã biết

- Tối đa 2000 kết nối/server và `maxConnectionsPerIp` kết nối/IP/server (mặc định 500). Mỗi tài khoản tối đa 10 kết nối trên một server: giữ kết nối mới nhất, ngắt cũ nhất. Client có 5 phút để đăng nhập và phải tiếp tục gửi PING để không bị ngắt sau 20 giây im lặng.
- Hàng đợi mỗi kết nối tối đa 4 MB và 5000 gói, kể cả gói đang ghi. Client không đọc sẽ bị gỡ và đóng bất đồng bộ; luồng áp dụng nhật ký và bầu chọn không chờ thao tác mạng của client.
- Tối đa 5 lần sai trong 30 giây cho mỗi cặp IP/tài khoản tại từng server. Tổng số đã sai và đang băm không vượt 5: đủ 5 lần sai thì LOCKED; chỉ đầy vì các lần đang băm thì RETRY, chưa tính là sai. Đăng nhập đúng xóa số đã sai nhưng vẫn giữ số đang băm. Số đếm không đồng bộ giữa ba server, nên đổi server có hạn mức riêng.
- CREATE mới bị từ chối nếu người bán đã có 20 phiên đang mở, gồm phiên chờ bắt đầu; chỉ kiểm tra ở service trước khi ghi. Nhật ký cũ vẫn được dựng lại đầy đủ dù từng cho mở hơn 20 phiên. Không hạn chế đăng ký theo IP để hỗ trợ bài kiểm thử nhiều người dùng trên một máy; vẫn chịu hạn mức kết nối và chi phí băm mật khẩu.
- Nhật ký, lịch sử và kết quả `op` được giữ trong bộ nhớ, tăng theo lượng sử dụng; chưa có snapshot hay lưu trữ phân tầng. HISTORY trả tối đa 5000 lượt mới nhất, LIST tối đa 300 phiên.
- Server vừa khởi động cần có chủ và bắt kịp nhật ký trước khi đăng nhập được. Một server đã bắt kịp còn sống vẫn cho đọc khi mất đa số; một server vừa khởi động riêng lẻ trả `RETRY` thay vì báo sai mật khẩu.
- Khi nhận chức, chủ mới bù mọi phiên còn RUNNING có hạn trước giờ cụm + 15 giây thành 15 giây kể từ lúc nhận chức, kể cả đã gián đoạn lâu. Thông báo trực tiếp chỉ phát sau lần bắt kịp đầu tiên; kết quả trong 24 giờ được gửi lại khi đăng nhập và có version để client lọc trùng.
- Multicast phát lại phiên RUNNING và phiên vừa kết thúc/hủy trong 60 giây tính từ dòng đổi trạng thái, không tính từ hạn kết thúc gốc.
- Chủ cũ bị cô lập có thể còn tự coi là chủ tối đa 2,5 giây trước khi phát hiện mất đa số; trong cửa sổ đó lỗi luật như CLOSED/TOO_LOW có thể dựa trên sổ cũ. Không thể xác nhận OK cho lệnh ghi mới nếu thiếu đa số. Chưa áp dụng xác minh quorum riêng cho mỗi lỗi luật.
- Nên nâng cấp đồng thời cả ba server để thống nhất chính sách nhận lệnh mới. Hạn mức 20 phiên chỉ được kiểm tra trước khi ghi CREATE, không nằm trong apply nên không làm thay đổi lịch sử cũ khi dựng lại.
- Lỗi runtime của listener thông báo chỉ được ghi log sau khi đã đổi trạng thái; lỗi trong chính bước áp dụng nhật ký vẫn được ném để server dừng an toàn, không bỏ qua dòng lỗi.
