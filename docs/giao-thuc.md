# Giao thức tin nhắn

Máy tính và điện thoại trao đổi tin nhắn dạng JSON với máy chủ qua WebSocket (đường dẫn `/ws`). Mỗi tin có trường `type`. Khung tin tối đa 64 KB, máy chủ chỉ chuyển tiếp những trường cần thiết. Hình và tiếng không đi qua máy chủ mà đi trực tiếp giữa hai thiết bị.

## Tự lấy cấu hình server

Chế độ `--lan` của server cung cấp `GET /connection-info`: JSON gồm `app=PocketDock`, `version=1`, `transport=rmi`, `status` (`starting`, `ready`, `error`), `publicUrl`, `registryPort`, `servicePort`, và `message` khi lỗi. Không chứa mã ghép nối hoặc quyền quản lý phiên. Desktop chỉ cần IP server để gọi endpoint này, chờ HTTPS sẵn sàng rồi thiết lập RMI/WebSocket như bên dưới. Cách chạy server thông thường không bật endpoint này.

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
| `restart` | máy tính gửi | Yêu cầu điện thoại dựng lại kết nối trực tiếp |
| `ping` / `pong` | điện thoại hỏi máy chủ | Kiểm tra đường truyền còn sống không |

Desktop giới hạn thời gian mở WebSocket ở 6 giây và chờ xác nhận tạo/nối lại phiên ở 20 giây. Hết thời gian hoặc gửi tin thất bại thì đóng kết nối đó và chuyển sang luồng thử lại. Mỗi kết nối chỉ phát một sự kiện kết thúc; callback đã xếp hàng của kết nối cũ không được cập nhật giao diện của kết nối mới.

Điện thoại chờ tối đa 6 giây để mở WebSocket và 10 giây để nhận trả lời ghép nối/nối lại. Khi nhận `waiting_approval`, thời hạn mạng được hủy để người dùng có thể đọc hộp thoại trên desktop. Các lần thử nối lại luôn bị giới hạn bởi thời điểm hết hạn giữ phòng ban đầu; tin nhắn của socket đã đóng không thể kích hoạt lại phiên.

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
| `touch` | Tọa độ chạm: hành động `down`, `move`, `up`, mã ngón tay, `x` và `y` từ 0 đến 1 (tỉ lệ theo hình màn hình), tối đa khoảng 60 tin mỗi giây |

## Bốn làn hình và tiếng

Máy tính dựng sẵn bốn làn trong đề nghị kết nối, theo thứ tự: hình màn hình (máy tính gửi), tiếng loa (máy tính gửi), hình webcam (điện thoại gửi), tiếng micro (điện thoại gửi), rồi kênh dữ liệu. Nhờ vậy khi điện thoại bật webcam hay micro chỉ cần gắn nguồn vào làn có sẵn, không phải thương lượng lại.
