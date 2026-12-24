# HDZip Android 0.1.0

Bản thử nghiệm độc lập cho Android 8 trở lên, giao diện Kotlin Android Views, xử lý ZIP bằng Zip4j 2.11.5. Không khai báo quyền Internet hoặc quyền quản lý toàn bộ tệp. Android cấp quyền theo lựa chọn của người dùng.

## Cách dùng

- Giải nén → Chọn tệp ZIP → nhập mật khẩu nếu cần → Chọn thư mục lưu. Kết quả nằm trong thư mục HDZip có mã riêng.
- Nén ZIP → Chọn tệp → chọn một hoặc nhiều tệp → tùy chọn mật khẩu AES → Chọn thư mục lưu. Để trống mật khẩu để tạo ZIP thông thường. Tên tệp vẫn hiển thị trong ZIP có mật khẩu.
- Nên thử trước với bản sao dữ liệu. Giữ ứng dụng mở và kiểm tra dung lượng trống. Khi gặp lỗi hoặc hủy, ứng dụng yêu cầu nhà cung cấp lưu trữ xóa kết quả vừa tạo. Nếu tiến trình bị dừng đột ngột, có thể còn dữ liệu dở dang.

## Phạm vi

Hỗ trợ ZIP thông thường, tối đa 16 GiB dữ liệu chưa nén mỗi tác vụ và 10.000 mục khi giải nén. Đây là giới hạn phần mềm, không phải xác nhận đã chạy thành công ở kích thước đó. Không hỗ trợ RAR, 7z, ZIP nhiều phần, nén nguyên thư mục và tác vụ nền. Không dùng để xác thực tính toàn vẹn của toàn bộ kho ZIP. Bản thử nghiệm chưa chạy trên thiết bị thật.

## Build thủ công

Trên nhánh mặc định của repo GitHub, mở Actions → HDZip APK → Run workflow. Tải HDZip-debug trong Artifacts và giải nén để lấy APK. Artifact hết hạn sau 3 ngày. Workflow không chạy khi push. Mỗi máy chạy mới có thể ký bằng khóa debug khác. Khi chữ ký khác nhau, cần gỡ bản cũ trước khi cài hoặc cấu hình khóa ký ổn định cho các bản phát hành.

Build tại máy với JDK 17, Gradle 8.11.1, Android SDK 35 và Build Tools 35.0.0. Đặt ANDROID_HOME rồi chạy `gradle testDebugUnitTest assembleDebug`. APK nằm tại `app/build/outputs/apk/debug/app-debug.apk`.

Thư viện và giấy phép nằm trong app/src/main/assets/THIRD_PARTY_NOTICES.txt.
