# PocketDock

**Sử dụng Java, Kotlin, Java RMI và WebRTC để xây dựng hệ thống PocketDock kết nối thiết bị di động thành thiết bị ngoại vi không dây cho máy tính theo mô hình P2P**

Đồ án cơ sở 4, Trường Đại học Công nghệ thông tin và Truyền thông Việt - Hàn (VKU). Giảng viên hướng dẫn: ThS. Nguyễn Thanh Cẩm. Nhóm thực hiện: Nguyễn Hữu Quốc Bảo, Nguyễn Tam Huy Hoàng.

## Đồ án làm gì

Nhiều khi ta có sẵn một chiếc điện thoại hoặc máy tính bảng nhưng không dùng đến. PocketDock cho phép dùng chúng như các thiết bị đi kèm của máy tính Windows hoặc MacBook (macOS):

- **Màn hình phụ cảm ứng:** xem máy tính trên điện thoại. Trên Mac, chạm để kích hoạt nút hoặc liên kết, chạm đúp để mở menu nếu ứng dụng hỗ trợ. Hai thao tác này giữ nguyên vị trí con trỏ. Vuốt hai ngón để cuộn có quán tính. Xem [giao thức cử chỉ](docs/giao-thuc.md#cử-chỉ-cảm-ứng).
- **Bàn di chuột:** rê hoặc chạm bằng một ngón để điều khiển con trỏ (có thanh chỉnh tốc độ chuột từ `0.5×` đến `4.0×`, lưu trên trình duyệt), vuốt hai ngón để cuộn tại vị trí con trỏ. Có nút nhấp trái và nhấp phải.
- **Bàn phím từ xa & Clipboard 2 chiều:** chọn ô nhập trên máy tính, mở **Bàn phím** trên điện thoại, soạn tiếng Việt rồi bấm **Gửi văn bản**; ở chiều ngược lại, bấm **Gửi clipboard** trên máy tính để đẩy nhanh đoạn văn bản đang sao chép sang điện thoại với nút sao chép 1 chạm. Có các phím Enter, Esc, Tab, Xóa lùi, Sao chép và Dán.
- **Trình chiếu:** mở bài chiếu trên máy tính rồi chọn **Trình chiếu** ở thanh dưới của điện thoại. PocketDock gửi phím sang cửa sổ đang được chọn để lùi, tiến hoặc thoát bài chiếu. Đồng hồ chạy trên điện thoại.
- **Loa:** phát âm thanh của máy tính ra điện thoại.
- **Webcam:** dùng camera của điện thoại làm webcam cho máy tính.
- **Micro:** dùng micro của điện thoại làm micro cho máy tính.
- **Truyền tệp P2P (SHA-256):** gửi/nhận tệp 2 chiều (tối đa 50 MB) qua WebRTC DataChannel `"file"` riêng, phân mảnh 16 KB, điều tiết luồng (`bufferedAmount` backpressure) và kiểm chứng toàn vẹn SHA-256.
- **Tự tìm máy chủ LAN (UDP) & Giám sát mạng thời gian thực (Telemetry):** bấm **Quét LAN (UDP)** để tự tìm máy chủ đang chạy `./chay-server.sh` trong cùng Wi-Fi qua UDP Broadcast (`:48081`), và theo dõi RTT (hiện tại/TB/cao nhất), bitrate, FPS, mất gói, jitter, tuyến ICE cùng ngăn xếp giao thức (Java RMI / WebSocket / WebRTC / UDP) trong **Chi tiết kết nối**.

Máy tính mở ứng dụng và hiện một mã QR. Điện thoại quét mã bằng trình duyệt (Safari hoặc Chrome), người dùng trên máy tính chọn "Cho phép", sau đó hình và tiếng được truyền trực tiếp giữa hai thiết bị bằng WebRTC (mô hình P2P). Máy chủ chỉ giúp hai bên tìm thấy nhau lúc bắt đầu.

Trên Mac, hộp thoại ghép nối mặc định chọn **Thu nhỏ PocketDock khi điều khiển sẵn sàng** để cửa sổ PocketDock không che ứng dụng bạn muốn chạm hoặc cuộn. Sau khi ghép nối, đưa Chrome hoặc ứng dụng cần điều khiển ra trước. Mở lại PocketDock từ Dock để xem trạng thái phiên.

Trên điện thoại, bấm **Toàn màn hình** để xem hình laptop ở chế độ ngang, tận dụng tối đa màn hình mà không cắt hình. Bấm nút **×** ở góc trên trái để quay lại. Trình duyệt hỗ trợ sẽ mở toàn màn hình và khóa hướng ngang; nếu không hỗ trợ hoặc từ chối, trang phủ vùng hiển thị và tự xoay khung xem khi điện thoại đang dựng dọc. Chế độ dự phòng vẫn giữ điều khiển bằng chạm, nhưng thanh địa chỉ có thể còn hiển thị. Khi thu nhỏ hoặc kết thúc phiên, trang nhả khóa hướng màn hình. Tọa độ chạm được tính trên vùng hình thực tế và bỏ qua viền đen; khi xoay khung hoặc mất thao tác chạm, ứng dụng thả chuột để tránh kẹt kéo.

Âm thanh có hai điều khiển độc lập:

- **Trên máy tính:** sau khi ghép nối, bấm **Tắt truyền âm thanh** để dừng thu và gửi tiếng máy tính; bấm **Bật truyền âm thanh** để tiếp tục. Lựa chọn được giữ khi kết nối trực tiếp được dựng lại trong lần mở ứng dụng đó.
- **Trên điện thoại:** bấm **Bật tiếng / Tắt tiếng** để bật hoặc tắt loa của trang điều khiển. Điện thoại bắt đầu ở trạng thái tắt tiếng theo quy định tự phát của trình duyệt. Nếu máy tính ngừng truyền, trang sẽ hiển thị thông báo tương ứng.

Hai nút này không tắt micro điện thoại, webcam hay màn hình. Phần **Chi tiết kết nối** chứa trạng thái đường truyền, kiểm tra độ trễ và nhật ký khi cần chẩn đoán.

Chọn **Ngắt kết nối** trên máy tính hoặc điện thoại để dừng chia sẻ. Nếu điện thoại còn kết nối máy chủ, thao tác này kết thúc phiên ngay và ứng dụng máy tính hiện mã QR mới.

Khung xem webcam trên máy tính áp dụng thông tin xoay của từng khung hình WebRTC, giữ đúng hướng khi điện thoại dựng dọc hoặc xoay ngang. Tùy chọn **Lật ngang** lật hình sau khi đã chỉnh hướng.

Để đưa webcam và micro của điện thoại vào các ứng dụng họp như Zoom hoặc Teams, đồ án dùng các phần mềm có sẵn là OBS Virtual Camera và VB-Cable (Windows) hoặc BlackHole (macOS), không tự viết trình điều khiển.

## Phạm vi

Có làm: máy tính Windows 10/11 và macOS 13 trở lên (Mac chip Apple hoặc Intel); iPhone, iPad (iOS 16.4 trở lên) và điện thoại Android qua trình duyệt; cùng mạng Wi-Fi (đã cấu hình STUN; TURN dự phòng chưa triển khai); mỗi lần một điện thoại; các chức năng nêu trên.

Không làm: màn hình mở rộng thật, trình điều khiển ảo tự viết, Linux (Ubuntu chỉ dùng để lập trình), nhiều thiết bị cùng lúc.

## Tình hình hiện tại

Đang làm theo lộ trình các mốc M0 đến M7, thử nghiệm W1 đến W3 trên Windows, rồi viết báo cáo.

Đã xong và đã chạy thử trên Ubuntu với iPhone: ghép nối bằng mã QR, truyền hình thử và tiếng thử, dùng webcam và micro của điện thoại, giữ phòng 90 giây để nối lại, lưu lịch sử vào cơ sở dữ liệu, màn hình kiểm tra hệ thống.

Đã bổ sung Java RMI cho quản lý phiên desktop–server và RMI callback để máy chủ báo yêu cầu ghép nối, thay đổi trạng thái về desktop. Có cấu hình chạy trên cùng máy hoặc giữa hai máy trong LAN và bộ kiểm thử tích hợp RMI/WebSocket. Chưa xác nhận bản bổ sung này bằng demo trên hai máy vật lý; vẫn cần thử toàn bộ chức năng trên máy Windows sử dụng thực tế.

Đã viết xong nhưng **chưa thử trên máy Windows thật** (chờ đợt mượn máy W2): chụp màn hình thật, điều khiển chuột bằng chạm, lấy âm thanh của máy tính, đưa tiếng micro vào VB-Cable. Trên Ubuntu các phần này tự tắt và dùng hình thử, tiếng bíp để vẫn chạy được.

Để dành khi triển khai công khai: đóng gói bằng Docker, thuê máy chủ và tên miền riêng, máy chủ TURN tự dựng.

## Các thành phần

```text
pocketdock/
├── server/           Máy chủ Kotlin (Ktor): tạo phiên, kiểm tra mã, chuyển tin giữa hai bên
├── rmi-api/          Giao diện Java RMI và kiểu dữ liệu dùng chung giữa máy chủ, máy tính
├── web/              Trang web mở trên điện thoại (HTML, CSS, JavaScript)
├── desktop/          Ứng dụng máy tính (Java, JavaFX, webrtc-java)
│   ├── audio-helper/ Chương trình phụ C# lấy âm thanh máy tính Windows, và bản giả để thử trên Ubuntu
│   ├── audio-helper-mac/ Chương trình phụ Swift lấy âm thanh máy Mac (ScreenCaptureKit)
│   ├── pack/         File chạy nhanh và hướng dẫn cho bản Windows
│   └── pack-mac/     Script đóng gói PocketDock.app/DMG và hướng dẫn cho macOS
├── w1/               Các chương trình thử nhỏ chạy trên Windows (đợt thử W1)
├── docs/             Tài liệu (giao thức tin nhắn)
└── .github/          Quy trình dựng bản chạy trên Windows
```

## Công nghệ

- Máy tính: JDK 21, JavaFX 21, webrtc-java 0.20.0, ZXing (tạo mã QR), SQLite, Gson.
- Máy chủ: Kotlin 2.3, Ktor 3.5 (Netty, WebSocket).
- Trang web: HTML, CSS, JavaScript thuần, không dùng framework.
- Windows: chương trình phụ C# (.NET Framework 4.8, NAudio) để lấy âm thanh; đóng gói bằng jpackage trên GitHub Actions.
- macOS: chương trình phụ Swift (ScreenCaptureKit, macOS 13+) để lấy âm thanh và đọc quyền hệ thống; đóng gói `PocketDock.app`/DMG bằng jpackage.

## Bản macOS (MacBook)

Nhánh `macos` bổ sung macOS mà vẫn giữ nguyên toàn bộ phần Windows. Cùng một mã nguồn chạy được cả hai hệ điều hành; phần riêng của từng hệ được chọn lúc chạy.

| Chức năng | Windows | macOS |
|---|---|---|
| Chụp màn hình | webrtc-java | webrtc-java (cần quyền **Ghi màn hình**) |
| Điều khiển chuột bằng chạm | `java.awt.Robot` | `pocketdock-audio-helper` (Trợ năng `AXUIElement`, cuộn `CGEvent`; `java.awt.Robot` dự phòng, cần quyền **Trợ năng**) |
| Âm thanh máy tính → điện thoại | `PocketDock.AudioHelper.exe` (C#, WASAPI) | `pocketdock-audio-helper` (Swift, ScreenCaptureKit), tự bỏ tiếng của chính PocketDock để không vọng lại |
| Micro điện thoại → ứng dụng họp | VB-Cable (`CABLE Input`) | BlackHole (`BlackHole 2ch`) |
| Webcam điện thoại → ứng dụng họp | OBS Virtual Camera | OBS Virtual Camera |
| Chạy tất cả trên một máy | `Chay-Cung-May.bat` / `--auto` | Nút **Tạo mã QR trên máy Mac này** / `./chay-mac.sh` |
| Bản đóng gói | `PocketDock.exe` | `PocketDock.app`, `PocketDock-macos.dmg` |

**Đóng gói trên Mac** (cần JDK 21 và Xcode Command Line Tools):

```bash
desktop/pack-mac/build-mac.sh
open desktop/dist/PocketDock.app
```

Kết quả là `desktop/dist/PocketDock.app` và `desktop/dist/PocketDock-macos.dmg`, đã có Java, JavaFX, WebRTC, máy chủ, trang web và chương trình phụ âm thanh. GitHub Actions (`build-macos.yml`) dựng DMG cho Mac chip Apple và Mac Intel.

**Sửa giao diện và cử chỉ điện thoại trên Mac.** Mở [chay-mac-web.command](chay-mac-web.command) từ Finder để bản PocketDock trong Applications dùng trực tiếp thư mục `web/` của project. Sau khi sửa HTML, CSS hoặc JavaScript, ngắt kết nối rồi quét mã QR mới. Mỗi lần khởi động PocketDock hãy dùng file này để tiếp tục nạp mã nguồn web. Có thể dùng `./chay-mac-web.command --lan` để thử màn hình và cảm ứng trong cùng Wi-Fi.

**Sửa Swift trên Mac.** Chạy `./chay-mac-web.command --helper-source` để build và nạp chương trình phụ Swift từ project qua PocketDock đã cài. Có thể thêm `--lan` khi thử qua Wi-Fi.

**Nhấp tương thích trên Mac.** Nếu ứng dụng đích không phản hồi khi chạm, bật **Cài đặt → Chạm màn hình trên Mac → Nhấp tương thích** trong PocketDock. Thay đổi áp dụng cho lần chạm kế tiếp và được lưu trên máy tính. Chế độ này nhấp chuột tại điểm chạm, sau đó trả con trỏ về vị trí trước đó. Tắt tùy chọn để dùng thao tác Trợ năng. Với bản cũ chạy qua `chay-mac-web.command`, có thể dùng tùy chọn `--mouse-clicks`.

**Sửa Java hoặc Kotlin trên Mac.** Chạy `./chay-mac.sh` để build và chạy từ mã nguồn. Sau khi sửa, thoát phiên chạy mã nguồn rồi chạy lại lệnh. Lần đầu có thể cần cấp quyền cho Terminal. Dùng `./chay-mac.sh --launcher` để mở màn hình nhập địa chỉ máy chủ khác. `./chay-server.sh` cũng chạy được trên Mac nếu đã có cloudflared.

**Lần đầu trên Mac**: bấm **Cấp quyền macOS**, bật PocketDock trong *Cài đặt hệ thống → Quyền riêng tư & Bảo mật → Ghi màn hình & âm thanh hệ thống* và *Trợ năng*, rồi thoát hẳn (Cmd+Q) và mở lại. Khi chạy bằng Terminal thì cấp quyền cho Terminal. App ký ad-hoc, chưa notarize; nếu macOS chặn, chạy `xattr -dr com.apple.quarantine /Applications/PocketDock.app`. Khi mở từ Finder, nhật ký nằm ở `~/Library/Logs/PocketDock`. Chi tiết xem [desktop/pack-mac/HUONG-DAN-MAC.txt](desktop/pack-mac/HUONG-DAN-MAC.txt).

## Chạy nhanh: Linux làm server, Windows mở ứng dụng

Trên Linux cần JDK 21 và cloudflared. Từ thư mục gốc project chỉ chạy:

```bash
./chay-server.sh
```

Script tự build phần thay đổi, chọn IP LAN, bật server/RMI và đường hầm HTTPS trong cùng một terminal. Terminal in địa chỉ cần nhập trên Windows. Giữ terminal mở; `Ctrl+C` dừng server và đường hầm. Có thể đặt `POCKETDOCK_RMI_HOST` trước khi chạy nếu máy có VPN hoặc nhiều card mạng và muốn chọn IP khác.

Trên Windows tải artifact **PocketDock-windows** của workflow GitHub Actions mới nhất, giải nén toàn bộ rồi mở `PocketDock.exe` hoặc `Chay-PocketDock.bat`. Bản đóng gói đã có Java, thư viện WebRTC và chương trình phụ âm thanh, không cần cài JDK hoặc build trên Windows.

1. Bấm **Quét LAN (UDP)** để tự tìm máy chủ trong mạng nội bộ, hoặc nhập tay IP máy chủ (ví dụ `192.168.1.12`); lần sau ứng dụng nhớ địa chỉ này.
2. Lần đầu, bấm **Cho phép kết nối trong mạng nội bộ** và chấp nhận hộp thoại Windows để cấu hình firewall cho ứng dụng trong LAN.
3. Bấm **Kết nối**. Ứng dụng tự lấy HTTPS và cổng registry từ server, chọn IP callback rồi hiện QR.
4. Điện thoại quét QR; trên Windows bấm **Cho phép**.

Không cần chép URL cloudflared, tìm IP Windows hoặc đặt biến môi trường. Server tự kiểm tra DNS/HTTPS trước khi báo sẵn sàng; ứng dụng chờ trong lúc này, lần đầu có thể mất 1–2 phút. Nếu cloudflared thoát hoặc bị giới hạn yêu cầu, server tự thử lại sau 60 giây, tối đa 3 lần; không cần chạy lại lệnh. Cấu hình địa chỉ được lưu ở `~/.pocketdock/connection.properties`; URL HTTPS được lấy mới mỗi lần mở app. Sau khi khởi động lại server Linux, mở lại ứng dụng Windows để lấy địa chỉ HTTPS mới.

Ba thiết bị cần truy cập được nhau trong LAN. Nếu firewall Linux đang bật, cần cho phép TCP 8081, 1099, 1100 từ máy Windows; script không tự thay đổi firewall Linux. Nút mạng Windows chỉ cho phép `PocketDock.exe` nhận TCP callback 1101 và UDP WebRTC từ cùng subnet. Vẫn cần OBS Virtual Camera/VB-Cable khi muốn đưa camera/micro vào ứng dụng họp.

### Java RMI trong quản lý phiên

Desktop dùng Java RMI để tạo phiên, cho phép hoặc từ chối điện thoại, kết thúc phiên và truy vấn trạng thái. Máy chủ Kotlin/JVM triển khai giao diện Java trong `rmi-api/`; bộ điều phối phiên dùng chung trạng thái với WebSocket và xử lý tuần tự các thay đổi.

- **Java RMI:** desktop gọi nghiệp vụ quản lý phiên trên server; server gọi đối tượng `SessionCallback` do desktop export để báo thiết bị xin ghép nối và thay đổi trạng thái. Hỗ trợ hai máy trong LAN; chế độ `--auto` tiếp tục chạy cùng máy.
- **WebSocket:** gắn kết nối desktop vào phiên đã tạo; điện thoại ghép nối, nhận thông báo; hai bên trao đổi SDP/ICE và nối lại phiên.
- **WebRTC:** truyền hình, tiếng và thao tác chạm giữa máy tính và điện thoại theo mô hình P2P.

Registry RMI mặc định dùng cổng 1099, dịch vụ dùng cổng 1100 và callback trên desktop dùng cổng 1101. Mặc định các cổng chỉ lắng nghe tại `127.0.0.1`; khi chạy LAN cần cấu hình địa chỉ có thể truy cập từ máy bên kia. Mỗi phiên có mã quyền quản lý 256 bit riêng, không đưa vào mã QR và không gửi cho điện thoại. Mã này được giữ trong desktop khi nối lại WebSocket, rồi mất hiệu lực khi phiên bị xóa. Điện thoại chỉ dùng trình duyệt, không gọi RMI.

Desktop đăng ký callback và máy chủ gọi thử chiều ngược trước khi hiện QR. Khi nối lại, callback được đăng ký lại cho kết nối mới. Callback cũ bị thu hồi; thông báo từ phiên/kết nối cũ không được cập nhật giao diện. Nếu callback mất kết nối, máy chủ kết thúc phiên và báo lỗi qua WebSocket thay vì để điện thoại chờ duyệt mãi. Callback chạy ngoài khóa quản lý phiên và có thời hạn kết nối/đọc, nên desktop chậm không giữ khóa của các phiên khác.

Đặt `POCKETDOCK_SESSION_TRANSPORT=websocket` để dùng luồng quản lý phiên tương thích không có RMI/callback. Desktop không tự đổi sang WebSocket khi RMI lỗi. Cần build lại cả server và desktop cùng phiên bản khi thay giao diện RMI.

## Chạy thử trên máy phát triển

Cần JDK 21 và cloudflared (để điện thoại truy cập được qua HTTPS). Giữ các thư mục `server/`, `desktop/`, `rmi-api/` cùng cấp khi build. Bảo đảm các cổng 8081, 1099, 1100, 1101 chưa bị chiếm. Mở ba cửa sổ dòng lệnh:

```bash
# 1. Máy chủ
cd server && ./gradlew run

# 2. Đường hầm HTTPS cho điện thoại
cloudflared tunnel --url http://localhost:8081

# 3. Ứng dụng máy tính (dán địa chỉ trycloudflare.com của bước 2)
cd desktop && POCKETDOCK_PUBLIC_URL=https://xxxx.trycloudflare.com ./gradlew run
```

Nếu đổi cổng RMI, đặt biến môi trường tương ứng cho cả hai tiến trình; không đưa các cổng RMI qua đường hầm HTTPS.

Quét mã QR bằng điện thoại cùng mạng Wi-Fi, rồi chọn "Cho phép" trên máy tính. Địa chỉ trycloudflare.com đổi sau mỗi lần chạy. Sau khi sửa mã máy chủ phải khởi động lại máy chủ và quét mã QR mới.

Chạy kiểm thử: `cd server && ./gradlew test` và `cd desktop && ./gradlew test`. Kiểm thử JavaScript cần Node.js 22 trở lên: `node --test tests/web-signaling.test.cjs` từ thư mục gốc. Bộ kiểm thử có các trường hợp mã QR hết hạn, gắn phiên RMI muộn, nối lại khi một bên đã quá hạn, lỗi gửi WebSocket và callback từ kết nối cũ.

## Cấu hình thủ công và kiểm tra riêng RMI

Các lệnh dưới đây dành cho việc kiểm tra hoặc cấu hình đặc biệt. Cách chạy hằng ngày ở mục "Chạy nhanh" không cần các biến môi trường này.

Ví dụ máy B chạy server có IP `192.168.1.20`, máy A chạy desktop có IP `192.168.1.10`. Thay hai IP bằng địa chỉ thật. Hai máy phải truy cập trực tiếp được nhau; mạng Wi-Fi có chế độ cách ly thiết bị sẽ chặn callback. Các lệnh dưới đây dùng PowerShell trên Windows.

Trên máy B, từ thư mục gốc repo:

```powershell
cd server
$env:POCKETDOCK_RMI_HOST="192.168.1.20"
.\gradlew.bat run
```

Mở terminal thứ hai trên máy B để tạo HTTPS cho điện thoại:

```powershell
cloudflared tunnel --url http://localhost:8081
```

Trên máy A, từ thư mục gốc repo, dùng địa chỉ HTTPS vừa nhận:

```powershell
cd desktop
$env:POCKETDOCK_SERVER="http://192.168.1.20:8081"
$env:POCKETDOCK_RMI_CALLBACK_HOST="192.168.1.10"
$env:POCKETDOCK_PUBLIC_URL="https://xxxx.trycloudflare.com"
.\gradlew.bat run
```

Nếu dùng bản đóng gói với cấu hình thủ công, đặt các biến tương tự trong PowerShell rồi chạy `.\PocketDock.exe`, không thêm `--auto`. Khi có biến `POCKETDOCK_SERVER`, ứng dụng dùng cấu hình môi trường và bỏ qua màn hình nhập IP. Trên Linux, dùng `export TEN_BIEN=gia_tri` và `./gradlew run` thay cú pháp PowerShell.

Cho phép TCP vào máy B ở cổng 8081, 1099, 1100 và vào máy A ở cổng 1101 trên firewall của mạng riêng. Không chuyển tiếp các cổng RMI qua cloudflared. Bản RMI này dùng TCP không mã hóa, dành cho LAN tin cậy; không mở trực tiếp ra Internet. `POCKETDOCK_SERVER` và `POCKETDOCK_RMI_HOST` trên desktop phải dùng cùng tên/IP server; địa chỉ HTTPS cho điện thoại đặt riêng ở `POCKETDOCK_PUBLIC_URL`. Nếu không đặt IP callback, desktop tự chọn địa chỉ nguồn của kết nối tới registry; máy có VPN/nhiều card mạng nên đặt rõ như ví dụ.

Khi điện thoại quét QR, server gọi `onJoinRequested()` qua RMI về máy A để hiện hộp thoại. Khi cho phép hoặc ngắt phiên, `onStateChanged()` báo trạng thái; xem các dòng `RMI callback` trong `desktop/ketqua/m4-nhat-ky.txt` khi chạy bằng Gradle (bản đóng gói ghi trong `ketqua/` của thư mục chạy).

Có thể kiểm tra riêng RMI hai chiều mà không mở JavaFX/điện thoại. Sau khi build server hoặc desktop, từ gốc repo trên máy A chạy (dừng desktop để giải phóng cổng 1101):

```powershell
$env:POCKETDOCK_RMI_HOST="192.168.1.20"
$env:POCKETDOCK_RMI_CALLBACK_HOST="192.168.1.10"
java -cp "rmi-api/build/libs/*" com.pocketdock.rmi.SessionControlProbe
```

Kết quả mong đợi gồm `RMI callback: WAITING`, `RMI callback: ENDED` và `create/status/approval guard/end + callbacks OK`. Đây là chương trình demo console, không tạo luồng hình/tiếng WebRTC.

## Kiểm tra máy có đủ điều kiện chạy không

Trong ứng dụng có màn hình "Kiểm tra hệ thống", kèm nút "Xuất báo cáo lỗi" để lưu một file chữ gửi cho người hỗ trợ. Có thể chạy kiểm tra mà không mở giao diện:

```bash
PocketDock.exe --selftest        # bản đóng gói trên Windows
./gradlew run --args="--selftest"   # khi đang phát triển
```

Kết quả được in ra màn hình và ghi vào `ketqua/selftest.txt`.

## Bản chạy trên Windows

GitHub Actions dựng bản chạy cho Windows ở mỗi lần đẩy mã lên (xem tab Actions). Tải gói `PocketDock-windows`, giải nén rồi chạy `PocketDock/PocketDock.exe`. Bản này chưa được ký số nên Windows có thể hiện cảnh báo SmartScreen.

Mặc định `PocketDock.exe` và `Chay-PocketDock.bat` mở màn hình nhập IP server Linux. Để chạy cả server lẫn desktop trên một máy Windows, dùng `Chay-Cung-May.bat` (hoặc `PocketDock.exe --auto`). Chế độ cùng máy tự bật server đi kèm và đường hầm HTTPS cloudflared, lấy địa chỉ cho điện thoại rồi hiện QR; đóng ứng dụng thì cả hai cùng tắt. Máy cần có Internet, và lần đầu chương trình tự tải cloudflared. Khi phát triển trên Ubuntu cũng dùng được: chạy `cd server && ./gradlew installDist` một lần, rồi `cd desktop && ./gradlew run --args="--auto"` (cần cài sẵn cloudflared).

## Biến môi trường

| Biến | Ý nghĩa | Mặc định |
|---|---|---|
| `PORT` | Cổng của máy chủ | 8081 |
| `TOKEN_TTL_SECONDS` | Thời gian mã QR còn hiệu lực (giây) | 120 |
| `STUN_URLS` | Danh sách máy chủ STUN | STUN của Google |
| `TURN_URLS` | Danh sách URL máy chủ TURN có sẵn, phân cách bằng dấu phẩy, dùng cho phiên quản lý qua RMI | để trống |
| `TURN_USERNAME`, `TURN_CREDENTIAL` | Thông tin xác thực cho máy chủ TURN | để trống |
| `WEB_DIR` | Thư mục trang web mà máy chủ phát | `../web` |
| `POCKETDOCK_RMI_REGISTRY_PORT` | Cổng registry RMI, đặt giống nhau trên server và desktop | 1099 |
| `POCKETDOCK_RMI_SERVICE_PORT` | Cổng dịch vụ RMI của server, khác cổng registry | 1100 |
| `POCKETDOCK_RMI_HOST` | IP/tên server ghi trong RMI stub; trên desktop có thể bỏ để lấy host từ `POCKETDOCK_SERVER` | server: `127.0.0.1` |
| `POCKETDOCK_RMI_BIND` | Địa chỉ server lắng nghe RMI; có thể đặt `0.0.0.0` để nghe mọi card mạng | giống `POCKETDOCK_RMI_HOST` |
| `POCKETDOCK_RMI_CALLBACK_HOST` | IP của desktop mà server gọi ngược tới | tự chọn theo đường tới registry |
| `POCKETDOCK_RMI_CALLBACK_PORT` | Cổng callback trên desktop | 1101 |
| `POCKETDOCK_RMI_CALLBACK_BIND` | Địa chỉ desktop lắng nghe callback | giống IP callback |
| `POCKETDOCK_SESSION_TRANSPORT` | Desktop dùng `rmi` hoặc `websocket` (tương thích) để quản lý phiên | `rmi` |
| `POCKETDOCK_SERVER` | Địa chỉ máy chủ mà ứng dụng máy tính nối tới | `http://localhost:8081` |
| `POCKETDOCK_PUBLIC_URL` | Địa chỉ điện thoại sẽ mở (phải là HTTPS) | giống `POCKETDOCK_SERVER` |
| `POCKETDOCK_DB` | File cơ sở dữ liệu SQLite | `~/.pocketdock/pocketdock.db` |
| `POCKETDOCK_SCREEN` | `real` ép chụp màn hình thật, `test` ép dùng hình thử | tự chọn theo hệ điều hành |
| `POCKETDOCK_MOUSE` | `real` ép điều khiển chuột thật, `off` ép tắt | tự chọn theo hệ điều hành |
| `POCKETDOCK_AUDIO` | `real` ép lấy âm thanh máy tính, `test` ép dùng tiếng bíp | tự chọn theo hệ điều hành |
| `POCKETDOCK_AUDIO_HELPER` | Đường dẫn tới chương trình phụ lấy âm thanh (`.exe` trên Windows, `pocketdock-audio-helper` trên macOS) | tự tìm |
| `POCKETDOCK_MIC_ROUTE` | `real` ép đưa tiếng micro vào VB-Cable/BlackHole, `off` ép tắt | tự chọn theo hệ điều hành |
| `POCKETDOCK_MIC_OUT` | Đoạn tên thiết bị phát nhận tiếng micro | `CABLE Input` (Windows), `BlackHole` (macOS) |
| `POCKETDOCK_AUTO` | `1` giống thêm `--auto`: tự bật máy chủ và đường hầm | tắt |
| `POCKETDOCK_SERVER_HOME` | Thư mục máy chủ đã build, dùng cho `--auto` | tự tìm |
| `POCKETDOCK_CLOUDFLARED` | Đường dẫn cloudflared, dùng cho `--auto` | tự tìm hoặc tự tải (Windows, macOS) |
| `POCKETDOCK_TUNNEL` | Đặt `off` để tắt đường hầm HTTPS và chạy qua HTTP mạng nội bộ | bật |
| `POCKETDOCK_DISCOVERY_PORT` | Cổng UDP lắng nghe gói tìm máy chủ LAN ở chế độ `--lan` (`off` để tắt) | `48081` |

"Tự chọn theo hệ điều hành" nghĩa là bật trên Windows và macOS, tắt trên hệ điều hành khác. Chất lượng chụp màn hình (720p hoặc 1080p) chọn trong tab Cài đặt của ứng dụng.

## Bảo mật khi ghép nối

- Mã phòng 72 bit và mã xác thực 128 bit, mã chỉ dùng một lần và hết hiệu lực ngay khi đủ 2 phút; quét mã quá hạn vẫn kích hoạt thông báo làm mới QR cho desktop.
- Nhập sai quá 5 lần trong 1 phút thì bên đó bị khóa tạm thời.
- Điện thoại chỉ được nối khi người dùng trên máy tính bấm "Cho phép".
- Điện thoại bị rớt mạng trong 90 giây thì nối lại được bằng mã tiếp tục dùng một lần mà không phải hỏi lại. Quá 90 giây phải quét mã QR mới.

Chi tiết tin nhắn xem [docs/giao-thuc.md](docs/giao-thuc.md).

## Bộ nhớ và tiến trình

`chay-server.sh` build bằng Gradle tạm thời (`--no-daemon`), giới hạn hai worker và chạy compiler Kotlin trong cùng JVM build. Sau khi build kết thúc, phần chạy server chỉ cần một JVM và một tiến trình cloudflared. Các JVM do IDE hoặc những lần build cũ tạo ra có vòng đời riêng; không tính toàn bộ tiến trình tên `java` thành RAM của server PocketDock.

Mặc định heap server tối đa 256 MiB, bộ đệm direct Java tối đa 64 MiB; server dùng nhóm luồng Netty nhỏ cho phạm vi một điện thoại. Bản desktop có heap tối đa 384 MiB và direct memory tối đa 128 MiB. Đây không phải giới hạn tổng RSS của tiến trình: thư viện native WebRTC, codec, JavaFX và vùng nhớ khác vẫn nằm ngoài heap Java.

Khi đóng phiên, server hủy timer QR/nối lại, bỏ tham chiếu WebSocket và callback; thông tin giới hạn thử sai được dọn định kỳ và giới hạn tối đa 4096 địa chỉ. Desktop dispose các wrapper RTP của webrtc-java, dùng API tạo offer ngầm để tránh giữ bản SDP native qua callback `createOffer` ở phiên bản 0.20.0, và thu hồi hai bộ đệm video khi ngắt kết nối. Các test có kiểm tra tạo/đóng nhiều phiên, nối lại lặp lại và giải phóng tài nguyên WebRTC native.

Nút **Xuất báo cáo lỗi** bổ sung PID, heap dùng/đã cấp phát/tối đa, non-heap và số luồng. Đối chiếu thông tin này với RAM tiến trình trong Task Manager để phân biệt Java heap với native/GPU. RAM có thể giữ một mức cao sau khi dùng camera do JVM/allocator tái sử dụng vùng nhớ; cần theo dõi nhiều chu kỳ để phát hiện xu hướng tăng liên tục. Không dùng `System.gc()` định kỳ trong ứng dụng.

Phép đo kiểm tra trên Linux: sau 6.000 vòng tạo/đóng phiên RMI, RSS server khoảng 143–183 MiB, hai đợt cuối gần như giữ nguyên; histogram sau GC không còn đối tượng phòng/phiên đã đóng. Với 1.000 vòng tạo/đóng PeerSession native, RSS cuối bài đo giảm từ khoảng 168 MiB trước sửa xuống 79 MiB sau sửa; heap Java khoảng 2 MiB và 7 luồng. Bài đo PeerSession chỉ kiểm tra vòng đời, tạo offer và giải phóng, không truyền video thực tế; không dùng các con số này làm cam kết RAM trên Windows hoặc khi bật codec/camera/GPU. GC chỉ được gọi trong chương trình đo riêng để so sánh đối tượng còn sống.

## Hạn chế đã biết

- Khóa màn hình hoặc chuyển trình duyệt sang nền lâu trên iPhone có thể làm mất kết nối, vì trình duyệt bị hệ điều hành tạm dừng. Hiện giữ phòng 90 giây để nối lại khi trang còn sống.
- Webcam và micro đưa vào ứng dụng họp phải qua OBS Virtual Camera và VB-Cable.
- Chương trình điều khiển chuột (Robot của Java) không điều khiển được cửa sổ đang chạy với quyền quản trị.
- macOS: cần cấp quyền Ghi màn hình và Trợ năng; app ký ad-hoc nên mỗi lần build lại có thể phải bật lại quyền. Lấy âm thanh máy Mac cần macOS 13 trở lên.
- Chưa có màn hình mở rộng thật, chỉ nhân bản màn hình.
- Bộ cài chưa được ký số.
- Linux (Wayland) chưa hỗ trợ chụp màn hình và điều khiển chuột.
