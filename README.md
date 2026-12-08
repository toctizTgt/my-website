# Phát mạng (Android No-Root Hotspot & Whitelist Proxy)

Ứng dụng Android **không cần root** giúp phát mạng qua **Wi-Fi Direct + HTTP/CONNECT Proxy** kèm quản lý thiết bị, whitelist, thống kê lưu lượng và đổi mã truy cập không ngắt kết nối cũ.

## Tính năng
- **2 mã QR kết nối nhanh:** QR 1 quét để vào Wi-Fi (`WIFI:T:WPA;...`), QR 2 quét để tự động nhập mã truy cập qua portal (`http://<IP>:8282/?code=...`).
- **Tự ngắt khi vượt giới hạn (mặc định 3 GB):** Tuỳ chỉnh giới hạn tổng dung lượng (MB, `0` để tắt); chạm mức sẽ tự tắt phát mạng và gửi thông báo.
- **Tốc độ mạng trực tiếp (`KB/s`, `MB/s`):** Hiển thị tốc độ hiện tại cho tổng hệ thống và từng thiết bị.
- **Xem thiết bị kết nối:** Hiển thị IP, tên thiết bị, trạng thái hoạt động trực tiếp (`●`) và số lượng máy Wi-Fi Direct.
- **Whitelist & Duyệt tay / Mã truy cập:** Chỉ cho phép thiết bị được duyệt hoặc nhập đúng mã tại trang portal `http://192.168.49.1:8282`.
- **Thống kê thiết bị dùng nhiều mạng nhất:** Đếm chính xác byte tải xuống (`↓`) / tải lên (`↑`) theo từng thiết bị và tự động xếp hạng thiết bị tốn data nhất lên đầu.
- **Đổi mật khẩu không ngắt máy đã duyệt:** Đổi **Mã truy cập** chỉ áp dụng cho thiết bị mới; thiết bị đã nằm trong Whitelist tiếp tục dùng mạng bình thường.
- **Giữ kết nối ổn định:** Chạy Foreground Service (`connectedDevice`) với `WakeLock`, `WifiLock` hiệu năng cao và watchdog tự khôi phục nhóm Wi-Fi Direct / Proxy nếu bị ngắt.

## Cách kết nối từ thiết bị khác
1. Mở app **Phát mạng** và bấm **Bắt đầu phát**.
2. Trên máy khác (điện thoại / laptop), kết nối vào Wi-Fi `DIRECT-xx-PhatMang` với mật khẩu hiển thị trên app.
3. Cấu hình Proxy trên kết nối Wi-Fi đó:
   - **Thủ công:** Host `192.168.49.1`, Cổng `8282`
   - **Hoặc Tự động (PAC):** `http://192.168.49.1:8282/proxy.pac`
4. Mở trình duyệt bất kỳ hoặc truy cập `http://192.168.49.1:8282` để nhập mã truy cập (hoặc chờ chủ máy bấm **Duyệt**).

## Build APK trên GitHub Actions
Mỗi lần push lên nhánh `main`, workflow [`.github/workflows/build.yml`](.github/workflows/build.yml) sẽ tự động chạy unit test (`gradle test`) và build file `phatmang-debug-apk`.
