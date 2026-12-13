# Giao thức tin nhắn

Máy tính và điện thoại trao đổi tin nhắn dạng JSON với máy chủ qua WebSocket (đường dẫn `/ws`). Mỗi tin có trường `type`. Khung tin tối đa 64 KB, máy chủ chỉ chuyển tiếp những trường cần thiết. Hình và tiếng không đi qua máy chủ mà đi trực tiếp giữa hai thiết bị.

## Tự lấy cấu hình server

Chế độ `--lan` của server cung cấp `GET /connection-info`: JSON gồm `app=PocketDock`, `version=1`, `transport=rmi`, `status` (`starting`, `ready`, `error`), `publicUrl`, `registryPort`, `servicePort`, và `message` khi lỗi. Không chứa mã ghép nối hoặc quyền quản lý phiên. Desktop chỉ cần IP server để gọi endpoint này, chờ HTTPS sẵn sàng rồi thiết lập RMI/WebSocket như bên dưới. Cách chạy server thông thường không bật endpoint này.

### Tự động phát hiện máy chủ LAN (UDP Broadcast)

Khi chạy `--lan`, máy chủ đồng thời mở bộ lắng nghe UDP (`LanDiscovery`) trên cổng mặc định `48081` (có thể đổi hoặc tắt bằng `POCKETDOCK_DISCOVERY_PORT=off`). Khi người dùng bấm **Quét LAN (UDP)** trong mục *Dùng máy chủ khác*, ứng dụng desktop (`LanDiscoveryClient`) gửi gói UDP broadcast `POCKETDOCK_DISCOVER_V1` tới các địa chỉ broadcast của subnet IPv4 đang hoạt động và `255.255.255.255`. Máy chủ phản hồi unicast JSON cho đúng địa chỉ/cổng nguồn:

```json
{"app":"PocketDock","version":1,"name":"ten-may-chu","host":"192.168.1.12","httpPort":8081,"rmiPort":1099}
```

Desktop khử trùng lặp theo `host:httpPort` và tự điền địa chỉ máy chủ. Trình duyệt trên điện thoại không dùng bước này vì bị Web Sandbox giới hạn socket UDP thô.

## Quản lý phiên (Java RMI)

Giao diện `com.pocketdock.rmi.SessionControl` nằm trong `rmi-api/`, được server đăng ký với tên `PocketDockSessions`. Registry mặc định ở `127.0.0.1:1099`, dịch vụ ở `127.0.0.1:1100`. Đặt `POCKETDOCK_RMI_HOST` trên server để dùng IP LAN; địa chỉ bind có thể ghi đè bằng `POCKETDOCK_RMI_BIND`. Mỗi stub dùng socket factory chứa địa chỉ của chính endpoint, không dùng thuộc tính toàn JVM `java.rmi.server.hostname`. Không chuyển tiếp cổng RMI qua cloudflared.

| Lời gọi | Kết quả |
|---|---|
| `createSession()` | `SessionTicket(sessionId, controlToken)`, trong đó `controlToken` là quyền quản lý 256 bit |
| `registerCallback(sessionId, controlToken, callback)` | Xác thực quyền quản lý rồi đăng ký remote object trên desktop; gọi thử `onStateChanged` trước khi trả về |
| `approve(sessionId, controlToken)` | `true` khi chuyển từ chờ duyệt sang kết nối, `false` nếu trạng thái không phù hợp |
| `reject(sessionId, controlToken)` | Xóa phiên, gửi `rejected` cho điện thoại |
| `endSession(sessionId, controlToken)` | Xóa phiên, gửi `bye` cho điện thoại |
| `status(sessionId, controlToken)` | Trạng thái `WAITING`, `PENDING_APPROVAL`, `CONNECTED` hoặc `EXPIRED` khi QR đã hết hạn nhưng desktop chưa thay phiên |

Mọi lời gọi ngoài tạo phiên đều kiểm tra quyền quản lý; phiên đã bị xóa hoặc mã sai gây `SecurityException`. `controlToken` khác mã ghép nối trong QR và mã tiếp tục; chỉ desktop giữ nó, không ghi vào nhật ký. Mã này sống qua các lần nối lại WebSocket nhưng không sống qua lần khởi động lại desktop/server.

Sau khi tạo phiên qua RMI, desktop export `SessionCallback` trên cổng 1101 và gọi `registerCallback`. Server xác nhận kết nối ngược thành công rồi desktop mới gửi `attach_session` qua WebSocket với `sessionId` và `controlToken`. Máy chủ kiểm tra quyền, gắn socket vào phiên rồi trả `session_created` với mã ghép nối cho QR. Chỉ sau đó desktop mới hiện QR; thời hạn trong `session_created` là thời gian còn lại tính từ lúc tạo phiên RMI, làm tròn lên đến giây. Phiên hết hạn không thể gắn socket, kể cả khi tác vụ đếm giờ chưa chạy. Các lời gọi RMI và xử lý WebSocket dùng chung bộ điều phối để tránh thay đổi trạng thái đồng thời. Phiên chưa được gắn socket sẽ được xóa khi hết hạn QR.

`SessionCallback` có hai phương thức gọi qua mạng từ server về desktop:

- `onJoinRequested(sessionId, device)`: báo điện thoại xin ghép nối; với phiên đã đăng ký callback, không gửi lặp `join_request` qua WebSocket.
- `onStateChanged(sessionId, state)`: thông báo trạng thái ban đầu và các chuyển trạng thái `PENDING_APPROVAL`, `CONNECTED`, `REJECTED`, `ENDED`, `EXPIRED`, `PHONE_AWAY`, `PHONE_BACK`, `DESKTOP_AWAY`, `DESKTOP_BACK`. Các tin WebSocket đang dùng cho điều phối WebRTC/nối lại vẫn giữ nguyên.

Mỗi đăng ký callback có hàng đợi riêng, gọi tuần tự ngoài mutex của bộ điều phối. Nếu callback lỗi, server báo `rmi_callback_failed` qua WebSocket và hủy phiên. Khi resume, desktop export/đăng ký lại callback trước khi gửi `resume`; callback cũ được unexport và các sự kiện của kết nối/phiên cũ bị bỏ qua. Client RMI mức thấp chưa đăng ký callback vẫn nhận `join_request` qua WebSocket để tương thích; ứng dụng desktop mới luôn đăng ký callback trong chế độ RMI.

Luồng cũ qua `create_session`, `approve`, `reject`, `bye` vẫn có cho desktop đặt `POCKETDOCK_SESSION_TRANSPORT=websocket`. Các lệnh WebSocket `approve`, `reject`, `bye` không quản lý được phiên đã tạo bằng RMI. Không có cơ chế tự hạ sang luồng cũ khi RMI lỗi.

## Tin nhắn với máy chủ (WebSocket)

| Tin | Hướng | Ý nghĩa |
|---|---|---|
| `create_session` | máy tính gửi | Xin tạo phòng mới trong chế độ tương thích WebSocket |
| `attach_session` | máy tính gửi | Gắn socket vào phiên RMI bằng mã quyền quản lý |
| `control_rejected` | máy chủ gửi máy tính | Không được gắn socket: mã sai, phiên không chờ hoặc đã có desktop |
| `rmi_callback_failed` | máy chủ gửi máy tính | Không gọi được callback; phiên bị hủy, desktop báo lỗi và thử kết nối lại |
| `session_created` | máy chủ gửi | Trả về mã phòng, mã xác thực, thời hạn và danh sách STUN/TURN |
| `session_expired` | máy chủ gửi | Mã đã hết hạn |
| `join` | điện thoại gửi | Xin vào phòng, kèm mã phòng, mã xác thực và thông tin thiết bị |
| `waiting_approval` | máy chủ gửi | Báo điện thoại đang chờ máy tính cho phép |
| `join_request` | máy chủ gửi | Báo máy tính có thiết bị xin vào nếu chưa đăng ký RMI callback; desktop mới nhận qua `onJoinRequested` |
| `approve` / `reject` | máy tính gửi | Cho phép hoặc từ chối trong chế độ tương thích WebSocket |
| `rejected` | máy chủ gửi | Báo điện thoại bị từ chối |
| `joined` | máy chủ gửi | Báo điện thoại đã vào, kèm danh sách STUN/TURN, mã tiếp tục và thời hạn giữ phòng |
| `join_rejected` | máy chủ gửi | Vào phòng không được; lý do: `not_found`, `bad_token`, `expired`, `already_used`, `too_many_attempts` |
| `offer` | máy tính gửi | Đề nghị kết nối trực tiếp (chỉ máy tính gửi) |
| `answer` | điện thoại gửi | Trả lời đề nghị (chỉ điện thoại gửi) |
| `ice` | hai bên | Thông tin đường đi mạng; chỉ được chuyển tiếp khi phòng đã được cho phép |
| `bye` / `device_left` | hai bên | Một bên rời đi |

## Giữ phòng và nối lại

Khi một bên mất kết nối tới máy chủ, máy chủ giữ phòng "tạm vắng" 90 giây. Khi bất kỳ bên nào đã vắng đủ 90 giây, yêu cầu nối lại bị từ chối ngay; không chờ tác vụ dọn phòng chạy. Bên đó nối lại bằng mã tiếp tục (128 bit, dùng một lần, mỗi lần nối lại thành công thì được cấp mã mới) mà không cần quét lại mã QR và không hỏi "Cho phép" lần nữa.

| Tin | Hướng | Ý nghĩa |
|---|---|---|
| `resume_info` | máy chủ gửi máy tính | Mã tiếp tục của máy tính, gửi khi bấm "Cho phép" |
| `device_away` / `desktop_away` | máy chủ gửi | Bên kia tạm vắng, kèm thời gian giữ phòng |
| `resume` | hai bên gửi | Xin nối lại: vai trò, mã phòng, mã tiếp tục, thông tin thiết bị |
| `resumed` | máy chủ gửi | Nối lại thành công, kèm mã tiếp tục mới |
| `resume_rejected` | máy chủ gửi | Không nối lại được; lý do: `not_found`, `bad_token`, `expired`, `too_many_attempts` |
| `device_back` / `desktop_back` | máy chủ gửi | Bên kia đã quay lại |
| `restart_request` | điện thoại → máy chủ → máy tính | Báo WebRTC thất bại khi WebSocket vẫn mở, gửi một lần cho đến khi WebRTC kết nối lại |
| `restart` | máy tính gửi | Yêu cầu điện thoại dựng lại kết nối trực tiếp |
| `leave` | điện thoại gửi | Kết thúc phiên đã duyệt, thu hồi mã tiếp tục và báo `device_left` để máy tính tạo mã QR mới |
| `ping` / `pong` | điện thoại hỏi máy chủ | Kiểm tra đường truyền còn sống không |

Desktop giới hạn thời gian mở WebSocket ở 6 giây và chờ xác nhận tạo/nối lại phiên ở 20 giây. Hết thời gian hoặc gửi tin thất bại thì đóng kết nối đó và chuyển sang luồng thử lại. Mỗi kết nối chỉ phát một sự kiện kết thúc; callback đã xếp hàng của kết nối cũ không được cập nhật giao diện của kết nối mới.

Điện thoại chờ tối đa 6 giây để mở WebSocket và 10 giây để nhận trả lời ghép nối/nối lại. Khi nhận `waiting_approval`, thời hạn mạng được hủy để người dùng có thể đọc hộp thoại trên desktop. Các lần thử nối lại luôn bị giới hạn bởi thời điểm hết hạn giữ phòng ban đầu; tin nhắn của socket đã đóng không thể kích hoạt lại phiên.

Khi nhận `restart_request` từ điện thoại đang trong phiên đã duyệt, máy tính có thể gửi `restart` rồi gửi offer mới trong cùng phòng. Webcam và micro đã dùng được mở lại riêng. Nếu trình duyệt từ chối quyền của một thiết bị, trang hiện hướng dẫn bật lại ngay cạnh nút tương ứng.

## Kênh điều khiển trực tiếp

Sau khi kết nối trực tiếp, hai bên mở một kênh dữ liệu tên `control` để trao đổi tin JSON (trường `t`):

| Tin | Ý nghĩa |
|---|---|
| `hello` | Chào nhau khi kênh mở |
| `ping` / `pong` | Đo độ trễ |
| `hb` | Nhịp tim, điện thoại gửi 2 giây một lần |
| `system-audio` | Máy tính báo trạng thái truyền tiếng máy tính: `{"t":"system-audio","on":true}` hoặc `false`. Gửi khi kênh mở, khi nhận `hello` và khi người dùng bật/tắt. |
| `webcam`, `mic` | Điện thoại báo bật hoặc tắt webcam, micro |
| `ev` | Sự kiện như trang bị ẩn hoặc hiện lại, khóa màn hình |
| `touch` | Tọa độ chạm của từng ngón: hành động `down`, `move`, `up`, mã ngón tay `id`, `x` và `y` từ 0 đến 1 (tỉ lệ theo hình màn hình), tối đa khoảng 60 tin mỗi giây. Máy tính tự nhận ra cử chỉ từ chuỗi này (xem mục "Cử chỉ cảm ứng") |
| `input-capabilities` | Máy tính báo `version: 1` cho bàn di chuột và bàn phím. Cờ `presentation` bật điều khiển trình chiếu; cờ `permissionStatus` bật kiểm tra quyền. |
| `input` | Điện thoại gửi thao tác bàn di chuột hoặc bàn phím trong phiên đã duyệt |
| `input-result` | Máy tính trả `id` của yêu cầu văn bản và `ok` sau khi giao lệnh dán cho hệ điều hành |
| `input-status-request` / `input-status` | Điện thoại yêu cầu đọc quyền macOS. Máy tính trả `screen` và `accessibility` với giá trị `granted`, `denied` hoặc `unknown`. |
| `clipboard` | Máy tính gửi nhanh nội dung văn bản trong bộ nhớ tạm sang điện thoại: `{"t":"clipboard","text":"..."}` (tối đa 4.000 ký tự). |

### Bàn di chuột và bàn phím

Các lệnh `input` đi trên kênh `control` có thứ tự. Điện thoại chỉ bật hai chức năng sau khi nhận phiên bản tương thích trên chính kênh hiện tại.

| `action` | Trường đi kèm và ý nghĩa |
|---|---|
| `move`, `scroll` | `dx`, `dy` là độ dịch theo hai trục, số nguyên từ −160 đến 160. Cuộn theo chiều ngón tay, tại vị trí con trỏ. |
| `scroll-end` | Kết thúc cuộn khi nhấc ngón, hủy cử chỉ hoặc đổi chế độ. |
| `click`, `right-click` | Nhấn rồi nhả nút chuột tại vị trí con trỏ. |
| `key` | `key` trong danh sách `enter`, `escape`, `tab`, `backspace`, `left`, `right`, `copy`, `paste`. Hai phím cuối dùng Cmd trên macOS và Ctrl trên Windows. |
| `text` | `id` nguyên dương và `text` từ 1 đến 512 đơn vị UTF-16. Máy tính ghi đoạn văn vào bộ nhớ tạm và phát phím dán tới ứng dụng đang có tiêu điểm. |

Kênh nhận tối đa 4 KiB mỗi tin. Nhật ký của thao tác nhập liệu ghi loại lỗi. Xác nhận báo desktop đã phát tổ hợp phím dán. Nếu kênh mất giữa chừng, điện thoại giữ bản nháp và chờ người dùng kiểm tra ứng dụng đích trước khi gửi lại.

## Bốn làn hình và tiếng

Máy tính dựng sẵn bốn làn trong đề nghị kết nối, theo thứ tự: hình màn hình (máy tính gửi), tiếng loa (máy tính gửi), hình webcam (điện thoại gửi), tiếng micro (điện thoại gửi), rồi hai kênh dữ liệu `control` và `file`. Nhờ vậy khi điện thoại bật webcam hay micro chỉ cần gắn nguồn vào làn có sẵn, không phải thương lượng lại.

## Kênh truyền tệp P2P (`file`)

Truyền tệp hai chiều giữa máy tính và điện thoại chạy trên WebRTC DataChannel riêng mang nhãn `file` (SCTP có thứ tự, tin cậy) để dữ liệu lớn không gây nghẽn (head-of-line blocking) lên kênh `control`.

- **Khung điều khiển (UTF-8 JSON, `binary=false`):**
  - `{"t":"file-start","id":"...","name":"...","size":12345,"sha256":"<64-hex>"}`: khai báo tệp mới (tối đa 50 MiB). Trên Web qua HTTP nội bộ không có `crypto.subtle`, trường `sha256` có thể rỗng và bên nhận vẫn tính rồi trả mã băm trong `file-ack`.
  - `{"t":"file-ack","id":"...","ok":true,"sha256":"<64-hex>"}` hoặc `{"t":"file-ack","id":"...","ok":false,"error":"..."}`: xác nhận đã nhận đủ byte và kiểm chứng SHA-256.
  - `{"t":"file-cancel","id":"..."}`: hủy phiên truyền đang dở.
- **Khung dữ liệu (`binary=true`):** cắt tệp thành từng mảnh `16 KiB` (`16384` byte).
- **Điều tiết luồng (Backpressure):** tạm dừng gửi khi `bufferedAmount > 256 KiB` và tiếp tục khi hạ xuống `≤ 64 KiB` (dùng `onBufferedAmountChange` phía Java và sự kiện `bufferedamountlow` phía trình duyệt).
- **An toàn lưu tệp phía desktop:** lọc tên tệp chống path-traversal (`FileTransfer.sanitizeName`), ghi ra tệp tạm `.part` trong `~/Downloads/PocketDock/` cùng lúc cập nhật `MessageDigest("SHA-256")`. Chỉ đổi tên sang tệp đích khi khớp mã băm; sai mã băm hoặc lỗi sẽ xóa tệp `.part` ngay.

## Giám sát chất lượng mạng thời gian thực (Telemetry)

Cả hai phía đọc trực tiếp chuẩn W3C WebRTC `getStats()` (desktop mỗi 2 giây qua `NetworkStats`, web mỗi 1 giây qua `pollStats()`) mà không cần thêm kênh hay luồng gửi gói riêng:

- `candidate-pair` + `local-candidate` / `remote-candidate`: tuyến ICE đang hoạt động (`UDP`/`TCP`, `host`/`srflx`/`prflx`/`relay`) và độ trễ `currentRoundTripTime` (tính RTT hiện tại, trung bình và cao nhất).
- `outbound-rtp` (desktop) / `inbound-rtp` (web): độ phân giải, FPS và băng thông video tính từ độ chênh `bytesSent` / `bytesReceived`.
- `remote-inbound-rtp` (desktop) / `inbound-rtp` (web): tỉ lệ mất gói (`packetsLost`) và `jitter` (ms).
- Desktop đồng thời hiển thị ngăn xếp giao thức đang hoạt động trong mục **Chi tiết kết nối** (`Java RMI` + `WebSocket` + `WebRTC` + `UDP LAN`).

## Cử chỉ cảm ứng

Trên Mac, chạm và chạm đúp mặc định sử dụng thao tác Trợ năng tại điểm chạm. Tùy chọn **Nhấp tương thích** chuyển hai thao tác sang nhấp chuột ở điểm đó và trả con trỏ về vị trí cũ. Bộ cử chỉ cơ bản:

| Trên điện thoại | Trên máy tính |
|---|---|
| Chạm một lần | Kích hoạt nút hoặc liên kết tại điểm chạm |
| Chạm đúp (hai lần cách nhau tối đa 300 ms và 40 px) | Mở menu ngữ cảnh tại điểm chạm lần hai |
| Hai ngón kéo | Cuộn cửa sổ dưới điểm giữa hai ngón. Nội dung đi theo ngón tay và có quán tính khi nhấc tay. |

Cái giá của chạm đúp: một lần chạm phải chờ 300 ms (hết thời gian chạm đúp) mới được gửi đi để biết có lần chạm thứ hai không. Ba lần chạm liên tiếp là một nhấp phải rồi một nhấp trái. Đặt ngón tay xuống sẽ dừng cuộn quán tính ngay. Nếu nhấc ngón mà vẫn là một lần chạm hợp lệ, trang sẽ gửi thao tác chạm. Ngón thứ hai đặt xuống thì lần chạm của ngón đầu bị hủy.

Kéo một ngón (kéo thả), nhấn giữ (nhấp phải) và chụm/mở hai ngón (thu phóng) đã được viết sẵn trong `web/app.js` và `GestureInput` nhưng đang **tắt** bằng ba cờ `enableDrag`, `enableLongPress`, `enableZoom` trong đối tượng `GESTURE`, để hoàn thiện bộ cơ bản trước.

Trang điện thoại **tự nhận diện cử chỉ** vì trình duyệt biết kích thước ngón tay thật (px CSS), rồi gửi lệnh có nghĩa qua kênh `control`. Máy tính chỉ thực hiện. Tin cũ `touch` (tọa độ từng ngón, di chuyển con trỏ) vẫn được máy tính chấp nhận để tương thích với trang cũ, nhưng trang mới không gửi nữa.

| Tin | Ý nghĩa |
|---|---|
| `{"t":"g","k":"tap","x":,"y":}` | Nhấp chuột trái tại (x, y), từ 0 đến 1 theo hình màn hình |
| `{"t":"g","k":"rclick",...}` | Nhấp chuột phải |
| `{"t":"g","k":"scroll","dx":,"dy":,"p":"b"\|"c"\|"e","x":,"y":}` | Hai ngón kéo: `dx`, `dy` là tỉ lệ so với cả màn hình; `p` là pha (bắt đầu, đang cuộn, kết thúc); `x`, `y` là điểm giữa hai ngón. Sau khi nhấc tay, điện thoại tự gửi tiếp các tin `scroll` giảm dần (quán tính) với cùng điểm. |
| `hover`, `dstart`, `drag`, `dend`, `zoom` | Đang tắt trên trang điện thoại; máy tính vẫn hiểu |

Ngưỡng (theo chuẩn Android): ngón dịch quá 10 px CSS thì không còn là chạm; hai ngón cần dịch 10 px mới phân biệt cuộn với thu phóng; tin cuộn gửi theo nhịp vẽ màn hình. Ngón thứ ba bị bỏ qua.

**Trên macOS**, helper tìm điều khiển ở điểm chạm qua API Trợ năng rồi yêu cầu kích hoạt (`AXPress`) hoặc mở menu (`AXShowMenu`). Hai thao tác này giữ nguyên vị trí con trỏ. Điều khiển cần hỗ trợ thao tác tương ứng và PocketDock cần quyền Trợ năng. Cuộn vẫn dùng `CGEvent` theo điểm ảnh, nhắm vào cửa sổ dưới hai ngón và trả con trỏ về vị trí ban đầu khi kết thúc. Nếu helper không hoạt động, chế độ Robot vẫn hỗ trợ cuộn theo từng nấc.

### Vì sao cuộn mượt

Trackpad thật gửi sự kiện cuộn theo điểm ảnh, đều đặn khoảng 100 đến 120 lần mỗi giây, có pha (bắt đầu, đang cuộn, kết thúc) và quán tính. Cảm giác "khựng" thường đến từ ba chỗ, nên mỗi chỗ có một biện pháp:

| Nguyên nhân | Biện pháp |
|---|---|
| Tin từ điện thoại đến không đều (đồng hồ trình duyệt, mạng) | Điện thoại gửi theo nhịp vẽ màn hình (`requestAnimationFrame`). Chương trình phụ trên Mac **cộng dồn** các mức cuộn và nhả ra đều 125 lần mỗi giây theo hàm suy giảm mũ (hằng số thời gian 25 ms), như bộ điều khiển trackpad. Đo thử: tin đến cách nhau 5 đến 50 ms, sự kiện ra cách nhau 16 ms đều đặn, tổng quãng cuộn không đổi. |
| Hình phản hồi trên điện thoại chỉ 30 khung hoặc bị hạ khung khi màn hình đổi nhiều | Hình 720p chạy 60 khung/giây; bộ mã hóa được đặt `MAINTAIN_FRAMERATE` (hạ độ phân giải thay vì hạ khung) và trần bitrate 8 Mbit/s (10 Mbit/s cho 1080p30). Nhật ký ghi thống kê gửi hình mỗi 5 giây (`Gui hinh: ... khung/giay, han che=...`). |
| Luồng giao diện bận | Cử chỉ được xử lý trên luồng riêng, không chờ luồng JavaFX. Nhật ký ghi thống kê mỗi lần cuộn (`Cuon: ... khoang cach lon nhat ...`) để biết khựng do mạng hay do nơi khác. |
