# Đấu giá trực tuyến phân tán — Nhóm 05

Đồ án Lập trình mạng, Java thuần JDK 21, không cần Maven, Gradle hay thư viện ngoài. Ba server dùng TLS 1.3, bầu Server chủ và nhân bản nhật ký theo đa số; giao diện Swing và bảng giá UDP Multicast.

## Chạy trong ba lệnh

Mở PowerShell hoặc CMD tại thư mục dự án, cài JDK 21 trong `C:\Program Files\Java\jdk-21*` hoặc đặt `JAVA_HOME` tới JDK 21:

```powershell
.\auction.bat build
.\auction.bat start
.\auction.bat client
```

`start` tự `build` nếu chưa có lớp và tự `setup`. Lần đầu tạo khóa RSA 2048, chứng chỉ công khai, hai mật khẩu ngẫu nhiên riêng cho admin/kho khóa và ba thư mục dữ liệu mới. Mật khẩu tài khoản `admin` nằm ở thuộc tính `admin.password` trong `config/cluster.properties`; mở file cục bộ để xem, không đưa file này lên Git hoặc gửi cho client. Đăng ký tài khoản thường trong giao diện. `setup` chạy lại giữ nguyên khóa, cấu hình và dữ liệu; chỉ tự cấp quyền bỏ phiếu khi **chính lần chạy đó vừa tạo cluster.properties và cả ba thư mục dữ liệu đều chưa có**.

Với cụm mới, cấu hình mặc định `demo=true` tạo sẵn ba tài khoản `an`, `binh`, `chi`, cùng mật khẩu `demo1234`, và ba phiên mẫu do `chi` đăng. Có thể đăng nhập `an` và `binh` để thử đặt giá. Đặt `demo=false` trước khi dùng thật; thay đổi này không xóa tài khoản hoặc phiên mẫu đã lưu trong nhật ký.

## Giao diện AuctionHub

`auction.bat client` mở giao diện trong các package `client.ui` và `client.util`, giữ đường dẫn mã thiết kế để thuận tiện gộp nhánh. Đăng nhập/đăng ký dùng server thật. IP và Port mặc định đọc từ `client.properties`; địa chỉ nhập vào được ưu tiên, các server còn lại vẫn dùng để tự nối lại. Một phiên đăng nhập dùng chung một `AuctionClient` khi chuyển trang chủ, danh mục và phòng đấu giá; đăng xuất đóng phiên đó.

Trang chủ có bốn danh mục chính và **Tất cả phiên** để xem cả danh mục **Khác**. Nút **Đăng phiên** nhận tên, mô tả, một trong năm danh mục, giá khởi điểm, bước giá, thời lượng và thời gian chờ theo phút. Chọn một dòng rồi **Vào phòng**; giá, thời gian còn lại và lịch sử lấy từ server, cập nhật bằng gói đẩy. Các nút +50.000/+100.000/+500.000 tính từ giá hiện tại; số tối thiểu luôn hiện cạnh ô nhập. Mọi lượt đặt chỉ được xác nhận sau phản hồi OK; khi mất mạng nút đặt bị khóa và số đang nhập được giữ. Rời phòng trở về danh mục vừa mở.

Server không cung cấp ví, ảnh hay chat: giao diện không có chức năng giả cho các mục này. **Thông báo phiên** ghi nhận vượt giá, gia hạn, kết quả và đổi kết nối. Người bán chỉ được hủy khi server cho phép. Nút **Giám sát Server** chỉ hiện cho ADMIN, hỏi STATUS tới đúng từng máy; “Heartbeat cuối” là thời điểm nhận phản hồi STATUS gần nhất, độ trễ đồng bộ và số dòng còn thiếu lấy từ phản hồi của chủ. Các kênh đọc giám sát ngắn hạn được đóng sau truy vấn, không thay kết nối đang dùng để đấu giá. `auction.bat monitor` vẫn mở công cụ giám sát độc lập như trước.

Ảnh từ cụm thử thật: [đăng nhập](docs/anh/hub-dang-nhap.png), [trang chủ](docs/anh/hub-trang-chu.png), [danh mục](docs/anh/hub-danh-muc.png), [đăng phiên](docs/anh/hub-dang-phien.png), [phòng đấu giá](docs/anh/hub-phong-dau-gia.png), [giám sát](docs/anh/hub-giam-sat.png). Bộ ảnh hậu tố `-150` dùng mức scale 150%, xuất đúng số điểm ảnh của vùng nội dung.

```powershell
.\auction.bat monitor          # Đăng nhập admin, hỏi riêng từng server
.\auction.bat board            # Không đăng nhập; F11 bật/tắt toàn màn hình
.\auction.bat status
.\auction.bat kill 2           # Chọn đúng số Server chủ đang hiển thị
.\auction.bat start 2          # Phục hồi từ nhật ký và bắt kịp cụm
.\auction.bat stop             # Hoặc stop 2
.\auction.bat verify           # Đối chiếu ba nhật ký
.\auction.bat loadtest         # 300 client, 5 lượt mỗi client
.\auction.bat test             # Mọi lớp *Test có main, bật assertion
.\auction.bat test LogStoreTest
```

Lệnh test tự dựng cụm thử, in kết quả/thời gian từng lớp và lưu `build/test-results.csv`. Mặc định mã biên dịch ở `build/classes`, dữ liệu test ở `build/tests`; không cần khởi động cụm trình diễn để chạy test.

`start` chạy nền, ghi `logs/serverN.out.log`, `serverN.err.log` và hồ sơ PID kèm thời điểm bắt đầu. Chỉ tiến trình khớp cả hai giá trị mới bị dừng. Trên Windows, `stop` và `kill` đều kết thúc tiến trình, không hứa hẹn shutdown êm; lượt đã trả OK đã được ghi bền vững trên đa số. Không chạy hai bản cụm với cùng cấu hình/cổng hoặc cùng thư mục dữ liệu.

## Nhiều máy trong LAN

Trên một máy chuẩn bị cụm mới (thay ba địa chỉ bằng IP thật):

```powershell
.\auction.ps1 setup -Hosts '192.168.1.11,192.168.1.12,192.168.1.13'
```

Chép cùng bộ `config/cluster.properties`, `cluster.p12`, `server.crt` lên ba máy server bằng kênh tin cậy. Trên máy **nhận cấu hình chép sang và đang dựng cụm mới hoàn toàn**, chạy `auction.bat init`, đọc cảnh báo và gõ đúng `TAO CUM MOI` để cấp quyền bỏ phiếu. Máy vừa tự tạo cấu hình bằng setup đã được khởi tạo, không chạy init lại. Lệnh init từ chối nếu có dữ liệu; không dùng cho máy từng tham gia cụm.

Mỗi máy chạy `auction.bat start N` với đúng N của nó; dữ liệu `data/serverN` thuộc đúng server đó. Khi thay máy hoặc mất dữ liệu: chép cấu hình cũ rồi chạy `start N`, **không init**. Script in rõ chế độ chép lại dữ liệu, server chưa được bỏ phiếu cho tới khi bắt kịp. Việc cả ba thư mục data trên một máy LAN đều thiếu không chứng minh đây là cụm mới, nên setup với cấu hình có sẵn không bao giờ tự cấp lại phiếu.

Máy client chỉ cần JDK 21, mã đã build, `config/client.properties` và `config/server.crt`. Không chép khóa bí mật hay cấu hình server cho client. Nếu cấu hình đã tồn tại, `-Hosts` không sửa đè: dừng cụm rồi sửa địa chỉ nhất quán trong hai file properties và phân phối lại.

Cho phép TCP 7001–7003 (client), TCP 7101–7103 (nội bộ, chỉ các máy server) và UDP 7400 với nhóm 230.5.5.5 trong mạng riêng. Máy client chỉ cần truy cập cổng TCP client; bảng giá cần mạng LAN hỗ trợ Multicast. Có thể phải cấu hình Wi-Fi/switch; VPN và mạng khách thường chặn Multicast. Không mở các cổng này ra Internet.

## Kiểm thử và xử lý sự cố

Log báo lỗi bind: kiểm tra `status`, cổng và cấu hình; chỉ dừng PID của phiên do mình quản lý. Không dùng lệnh tắt toàn bộ Java. `start` chờ cổng TCP mở; cụm vẫn cần thêm thời gian ngắn để bầu chủ, theo dõi monitor trước khi đặt giá.

Lỗi chứng chỉ: dùng `server.crt` thuộc đúng `cluster.p12`; đừng tạo lại khóa cho một máy trong cụm cũ. Không tìm thấy JDK: sửa `JAVA_HOME`, script không dùng `java` trong PATH. Mất một server: chờ bầu chủ và tự nối lại; mất hai server: không đủ đa số để ghi. Bảng giá báo quá 5 giây: kiểm tra UDP, card mạng và chứng chỉ; gói cũ/phát lại không được tính là còn tín hiệu. Bảng giá là kênh hiển thị phụ, có thể mất gói; bộ phát chỉ giữ giá mới nhất mỗi phiên khi bị dồn tải. Monitor báo không truy cập: kiểm tra tài khoản ADMIN, mạng và log.

Lệnh bổ sung nhận đối số công cụ, ví dụ:

```powershell
.\auction.ps1 loadtest 300 5 config --hold 30
.\auction.ps1 verify data/server1 data/server2 data/server3 --committed 100
```

`verify` báo rõ thư mục, dòng bị sửa/hỏng và trả mã khác 0; không in stack trace. Khi hợp lệ, câu cuối là `KHÔNG PHÁT HIỆN SỬA ĐỔI`. Công cụ so sánh tiền tố, nhưng hash chain không chứng minh chống sửa toàn bộ lịch sử; cần bản sao tin cậy và `commitIndex` từ STATUS. Không sửa nhật ký đang chạy; trình diễn trên bản sao. Công cụ bỏ qua dòng cuối chưa đầy đủ. Xem [kịch bản trình diễn](docs/TRINH-DIEN.md) và [thiết kế](docs/THIET-KE.md).

Khi nén bài nộp, bỏ các thư mục `build`, `config`, `data`, `logs`.
