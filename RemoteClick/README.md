# Remote Click — Android

Ứng dụng nhận lệnh PRESSn, REPEATn, RELEASEn từ USB-serial CP2102 ở 9600 baud và click qua Android AccessibilityService.

- 31 cấu hình key0 … key30, bật/tắt riêng (tương ứng lệnh PRESS1 … PRESS31 từ ESP8266: PRESS1 → key0, …, PRESS31 → key30).
- Tọa độ X/Y theo pixel.
- Một lần hoặc Giữ (click ngay, sau ngưỡng giữ thì click lặp).
- Chu kỳ lặp 80–3000 ms; ngưỡng giữ 150–5000 ms.
- Dừng click khẩn cấp và ngắt USB.

## Build
Yêu cầu JDK 17+, Android SDK Platform 35. GitHub Actions build APK khi push vào nhánh remoteclick/** hoặc chạy thủ công. Tải artifact RemoteClick-debug-apk để lấy app-debug.apk.

## Cài đặt
1. Cài APK, nối CP2102 qua USB OTG.
2. Mở app, nhấn Kết nối USB và cấp quyền.
3. Bật dịch vụ Remote Click trong cài đặt Trợ năng.
4. Cấu hình 31 nút, tọa độ và chế độ, sau đó lưu.
5. Chuyển sang ứng dụng đích.

Mặc định tất cả nút tắt để tránh click ngoài ý muốn. Kiểm tra lại tọa độ nếu đổi hướng màn hình hoặc độ phân giải.
