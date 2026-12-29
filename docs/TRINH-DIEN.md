# Kịch bản bảo vệ đồ án

## 1. Chuẩn bị

Chạy `auction.bat build`, `auction.bat start`, `auction.bat monitor`. Đăng nhập monitor bằng `admin` và mật khẩu trong cấu hình cục bộ. Mở hai hoặc ba `auction.bat client`, đăng ký tài khoản khác nhau, mở `auction.bat board`. Không chiếu nội dung `cluster.properties`, khóa hay mật khẩu lên màn hình.

Với cụm mới, `demo=true` mặc định tạo ba tài khoản `an`, `binh`, `chi`, cùng mật khẩu `demo1234`, và ba phiên mẫu do `chi` đăng. Dùng `an` và `binh` để đặt giá; `chi` là người bán nên không được đặt vào phiên của mình. Đặt `demo=false` trước khi dùng thật; tùy chọn này không xóa dữ liệu mẫu đã có trong nhật ký.

Chỉ rõ ba thẻ server, vai trò, nhiệm kỳ, lastIndex/commitIndex, số client, số dòng phụ còn thiếu và biểu đồ độ trễ 60 giây. Monitor dùng ba AuctionClient với ba cấu hình đơn server, nên không tự chuyển cả ba thẻ sang cùng một máy. Công việc mạng chạy ở luồng nền; server mất mạng không chặn EDT của Swing.

### Thao tác với AuctionHub

`auction.bat client` hiện mở LoginFrame của giao diện AuctionHub. Dùng tài khoản thật, IP/Port mặc định theo client.properties; có thể đổi để chọn server ưu tiên. Không còn tài khoản đăng nhập giả. Chọn danh mục trên thanh điều hướng hoặc **Tất cả phiên** ở trang chủ để tới cả danh mục **Khác**. Bấm **Đăng phiên**, chọn danh mục và nhập thời lượng/thời gian chờ theo phút. Chọn đúng dòng trước khi **Vào phòng**; thử chuyển qua lại trang chủ và danh mục để thấy phiên đăng nhập/kết nối được dùng chung.

Trong phòng, ba cột vẫn là thông tin sản phẩm, giá/đồng hồ/đặt giá, lịch sử/thông báo. Không có ví, ảnh hoặc chat giả. Cộng nhanh tính từ giá hiện tại; server quyết định mức tối thiểu và việc chấp nhận lệnh. **Thông báo phiên** thể hiện bị vượt giá, gia hạn, thắng/thua và đổi server. Khi mất mạng số đang nhập được giữ; chờ nối lại rồi đặt tiếp. **Rời phòng** quay về đúng danh mục vừa vào. Người bán có nút hủy, chỉ dùng được khi chưa có người đặt và phiên chưa đóng.

Nếu đăng nhập ADMIN, nút **Giám sát Server** mở bảng STATUS thật của từng máy ngay trong giao diện, kèm nhật ký đổi chủ. Thời điểm “Heartbeat cuối” là lần nhận STATUS thành công gần nhất; không suy diễn thời điểm heartbeat nội bộ mà server không gửi. Giám sát nhúng dùng đối tượng AuctionClient chung và các truy vấn trực tiếp ngắn hạn tới máy còn lại; giám sát độc lập bằng `auction.bat monitor` vẫn hoạt động như đoạn trên.

## 2. Đặt giá rồi tắt Server chủ

1. Tài khoản người bán tạo phiên giá khởi điểm 100.000 đ, bước 10.000 đ, thời lượng đủ dài. Hai tài khoản còn lại cùng theo dõi và đặt giá luân phiên; thử giá thấp và người bán tự đặt giá để thấy bị từ chối.
2. Ghi lại mã phiên, giá và lượt vừa trả OK. Quan sát ba server có nhật ký bắt kịp nhau. Bảng giá cập nhật qua UDP, client qua TLS/TCP.
3. Đọc số Server chủ từ monitor. Ví dụ chủ là 2: chạy `auction.bat kill 2` khi phiên đang diễn ra. Không chọn cố định 2 nếu chủ hiện tại khác.
4. Theo dõi thẻ mất kết nối, sự kiện đổi chủ và nhiệm kỳ tăng. Client tự nối lại, đăng nhập và theo dõi lại; tiếp tục đặt giá. Nếu phản hồi bị mất, client gửi lại cùng `op` để tránh tính hai lượt.
5. Chạy `auction.bat start 2`. Quan sát số dòng thiếu về 0, đối chiếu lịch sử. Lượt đã xác nhận trước sự cố phải còn. Đợi ENDED: mọi client cùng người thắng và giá cuối.
6. Nếu còn thời gian, tắt thêm một server để chỉ còn một máy: lệnh ghi không được xác nhận do thiếu đa số. Khởi động lại server trước khi làm bước tiếp theo.

Không cam kết thời gian bầu chọn cố định khi máy đang tải nặng. Về 0 giây, giao diện chờ kết quả ENDED từ server, không tự chọn người thắng theo đồng hồ máy client. Lượt gần cuối có thể gia hạn theo `extendSeconds` trong cấu hình.

Khi trình diễn dưới tải, mở sẵn PowerShell tại thư mục dự án trước khi bắt đầu:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass
```

Trong cửa sổ đã mở, gọi trực tiếp `.\auction.ps1 kill 2` hoặc `.\auction.ps1 stop 2`. File bat khởi động thêm PowerShell cho mỗi lệnh. `kill/stop` chỉ đọc hồ sơ PID và kiểm tra thời điểm bật, không tìm JDK hay gọi build/setup; tiến trình loadtest chạy ở mức ưu tiên BelowNormal.

Ba lần đo từ lúc gọi lệnh đến khi server chết, đều có 300 client đang giữ tải trên máy nêu ở mục 6:

| Cách gọi | Lần 1 (giây) | Lần 2 (giây) | Lần 3 (giây) |
|---|---:|---:|---:|
| Trước sửa, khởi động PowerShell mới | 11,191 | 8,576 | 8,381 |
| Sau sửa, khởi động PowerShell mới | 2,815 | 3,046 | 3,402 |
| Sau sửa, PowerShell đã mở sẵn | 0,405 | 0,220 | 0,213 |

Ở cách gọi khởi động mới, trước/sau sửa: khởi động PowerShell mất 4,24–6,22 / 1,37–1,67 giây; tìm JDK 0,39–0,61 / 0 giây; đọc hồ sơ PID 0,29–0,39 / 0,13–0,20 giây; Get-Process và kiểm tra thời điểm bật 0,28–0,34 / 0,09–0,18 giây. Cả hai không đọc cấu hình server. Tổng còn gồm các lệnh PowerShell khác và thao tác dừng tiến trình. Cách mở mới vẫn chưa đạt mục tiêu dưới 2 giây; cách mở sẵn đạt ở cả ba mẫu. Đây là các mẫu đo thực tế, không phải bảo đảm thời gian cố định.

## 3. Kiểm chứng 300 client

```powershell
.\auction.bat loadtest 300 5 config --hold 30
```

Chờ thông báo chuẩn bị đủ client rồi mới trình diễn sự cố. Công cụ dùng TLS thật, một tài khoản/kết nối cho mỗi client, cố ý gửi giá trùng và in p50/p95/p99. Trong 30 giây giữ tải có thể tắt chủ rồi khởi động lại ngay để cả ba server sẵn sàng lúc công cụ đối chiếu lịch sử. Chạy lần không sự cố trước để có mốc so sánh. Không diễn giải tổng số lệnh gửi là số lượt được chấp nhận: TOO_LOW và ALREADY_LEADING là từ chối nghiệp vụ có chủ ý.

Đọc từng kiểm chứng cuối: cùng người thắng, cùng lịch sử ba server, giá tăng, mọi lượt OK có đúng một lần, không có lượt lạ/trùng và người thắng là lượt cao nhất cuối cùng. Chỉ nói đạt nếu tiến trình trả mã 0 và toàn bộ kiểm chứng đạt. Chuẩn bị tài khoản có chi phí băm mật khẩu nên có thể mất thời gian; không tính giai đoạn đó vào thông lượng đặt giá.

## 4. Sửa một dòng nhật ký rồi verify

Chạy `auction.bat stop` rồi `auction.bat verify` để chụp trạng thái ổn định, tránh khóa file trên Windows. Dùng PowerShell sao chép riêng nhật ký, tuyệt đối không sửa dữ liệu gốc:

```powershell
New-Item build/demo-corrupt -ItemType Directory -Force
Copy-Item data/server1/auction.log build/demo-corrupt/auction.log
```

Mở bản sao bằng trình soạn thảo, đổi một ký tự của một dòng đầy đủ ở giữa, giữ nguyên dấu xuống dòng và lưu UTF-8 không BOM. Không chiếu dòng chứa thông tin tài khoản. Chạy:

```powershell
.\auction.bat verify build/demo-corrupt
```

Mong đợi mã lỗi khác 0 và một câu như `PHÁT HIỆN SỬA ĐỔI: build\demo-corrupt, dòng 2: mã băm không khớp nội dung`, không có stack trace. Khi các tệp hợp lệ, câu cuối là `KHÔNG PHÁT HIỆN SỬA ĐỔI`; tệp không đọc được có thông báo riêng và mã thoát khác 0. Đối chiếu phần đã xác nhận bằng `verify ... --committed N`, N lấy từ STATUS của chủ ở thời điểm chụp ổn định. Nhật ký không lưu commitIndex, đuôi chưa xác nhận có thể khác nhau hợp lệ. Hash chain phát hiện sửa cục bộ, không chống được kẻ có thể viết lại toàn bộ chuỗi và mọi bản sao tin cậy.

Chạy `auction.bat start` nếu cần trình diễn tiếp; bản sao lỗi nằm riêng trong build và không được đưa trở lại data.

## 5. Câu hỏi thường gặp

| Câu hỏi | Trả lời ngắn theo mã |
|---|---|
| Vì sao cần 3 server? | Cần 2/3 để ghi; một máy chết vẫn đủ đa số. |
| Vì sao không cho một máy còn lại tự nhận đặt giá? | Tránh hai phía cùng ghi khi mạng bị chia cắt, ưu tiên tính đúng đắn. |
| ACK có nghĩa gì? | Lệnh đã được ghi bền vững ở chủ và đủ đa số, đã áp dụng trước khi trả kết quả. |
| Có đúng một lần trên mạng không? | Mạng có thể gửi lại; máy chủ khử trùng theo người dùng và `op`, nên hiệu lực lệnh không bị nhân đôi. |
| Client nối server phụ thế nào? | Server phụ chuyển tiếp lệnh ghi tới chủ; lệnh đọc lấy trạng thái đã áp dụng ở bản sao đó, có thể trễ. |
| Đọc có tuyến tính hóa không? | Không khẳng định: đọc cục bộ có thể cũ; bảo đảm trọng tâm là ghi và dữ liệu đã xác nhận. |
| Ai quyết định người đặt giá? | Danh tính đã đăng nhập của kết nối, không tin user tự khai trong gói BID. |
| Vì sao TCP cần độ dài khung? | TCP là luồng byte, một lần read không tương ứng một thông điệp. |
| Mật khẩu có nằm trong log không? | Lưu salt và hash, không lưu mật khẩu gốc; cấu hình admin/keystore là bí mật phải bảo vệ. |
| TLS và Multicast bảo vệ gì? | TLS 1.3 bảo vệ kết nối; client ghim chứng chỉ cụm. UDP mang chữ ký RSA để kiểm tra nguồn/nội dung, không mã hóa giá. |
| UDP mất gói hoặc gói bị phát lại thì sao? | Chủ phát mỗi giây; kiểm tra version và time nằm trong chữ ký. Time từng phiên phải tăng; toàn cục cho đảo thứ tự tối đa 5 giây. Chỉ mốc toàn cục mới hơn làm mới tín hiệu. Quá 5 giây báo mất tín hiệu, không đặt giá qua UDP. |
| Vì sao đồng hồ client dùng nanoTime? | Đếm thời gian trôi từ remainMs của server, tránh việc người dùng chỉnh giờ máy. |
| Khôi phục server mất dữ liệu có init không? | Không: bắt kịp nhật ký rồi mới được bỏ phiếu. Setup có cấu hình cũ không cấp lại phiếu dù cả ba thư mục data thiếu. Init thủ công chỉ cho cụm mới, phải xác nhận và chưa có dữ liệu. |
| Có bảo vệ được mọi tình huống thực tế không? | Đây là đồ án: không có snapshot/compaction, giới hạn dung lượng, triển khai WAN và vận hành khóa cần phát triển thêm. |
| stop có shutdown êm không? | Trên Windows script kết thúc đúng tiến trình đã ghi PID/thời điểm; tính bền vững dựa vào ghi đĩa trước OK. |

## 6. Kết quả kiểm thử

Máy đo: Windows 11 Home 64 bit, Intel Core i7-13700H (14 nhân, 20 luồng), RAM khoảng 32 GB, JDK 21.0.10. Bảng ghi một lượt chạy bộ test; số liệu 300 client là một lần đo riêng trên cùng máy, không phải cam kết hiệu năng. Thời gian mỗi lớp gồm khởi động JVM và tạo dữ liệu thử, không gồm biên dịch.

| Lớp | Kết quả | Thời gian (giây) |
|---|---|---:|
| AuctionBookTest | ĐẠT | 1,024 |
| AuctionClientTest | ĐẠT | 16,140 |
| AuctionServerTest | ĐẠT | 44,146 |
| ChaosTest | ĐẠT | 71,373 |
| ClusterTest | ĐẠT | 39,881 |
| LogStoreTest | ĐẠT | 1,197 |
| MessageTest | ĐẠT | 0,419 |
| VerifyLogTest | ĐẠT | 2,777 |

Trong lần đo tải 300 client giữ 30 giây, Server chủ bị tắt khoảng giây 8,44 rồi khởi động lại sau 3 giây. Công cụ trả mã 0: 9.310 lệnh gửi, 2.921 lượt OK, 6.389 lượt TOO_LOW; 287,19 lệnh/giây; p50 525,58 ms, p95 1451,42 ms, p99 3245,09 ms. Cả sáu kiểm chứng đạt: cùng kết quả cuối, lịch sử ba server giống nhau, giá tăng, mỗi lượt OK xuất hiện đúng một lần và không có lượt lạ. Sau đó verify xác nhận ba nhật ký hợp lệ, giống nhau đủ 8.604 dòng.

Lượt chạy cuối đạt đủ 8 lớp, gồm bốn ca kiểm tra câu thông báo và mã thoát của verify. Đã kiểm chứng 50 lần CREATE rồi WATCH/HISTORY ngay ở hai server khác: khi chưa thấy phiên, server tự chờ bắt kịp tối đa 2 giây rồi tra lại một lần. Phép thử giết Server chủ 10 vòng giữ đủ 554 lượt đã trả OK, mỗi lượt đúng một lần và ba nhật ký giống nhau. Để chạy lại, dùng `auction.bat build` và `auction.bat test`; script sẽ tạo dữ liệu tạm trong `build/tests` và kết quả từng lớp ở `build/test-results.csv`.

Ảnh giám sát cụm thật:

- [Đủ 3 server](anh/giam-sat-binh-thuong.png)
- [Tắt Server chủ, còn 2 server](anh/giam-sat-mat-server.png)
- [Chỉ còn 1 server](anh/giam-sat-con-1-server.png)

