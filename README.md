# HDZip Android 0.3.1 Beta

Ứng dụng Android 8 trở lên cho CPU ARM64. HDZip dùng 7-Zip 26.06 C++ và bộ chọn tài liệu của Android. Không yêu cầu quyền Internet hoặc quyền quản lý toàn bộ tệp.

## Nén
1. Chọn **Nén** → **Chọn tệp** hoặc **Chọn thư mục**. Khi nén thư mục, HDZip giữ tên thư mục gốc và cấu trúc bên trong.
2. Chọn định dạng, mức nén, số luồng và sửa tên nếu cần. Đuôi mở rộng hiển thị riêng. Khi trùng tên tệp, có thể đánh số, đổi tên hoặc xác nhận thay thế. Nếu nơi lưu không cho đổi tên, HDZip có thể giữ cả hai bản.
3. Chọn nơi lưu và giữ ứng dụng mở. Tốc độ, phần trăm và thời gian dự kiến được tính riêng cho từng bước khi có đủ số liệu.

| Định dạng | Nguồn | Mật khẩu |
| --- | --- | --- |
| ZIP | Một hoặc nhiều tệp, thư mục | AES-256, ký tự ASCII in được |
| 7Z | Một hoặc nhiều tệp, thư mục | Có, ẩn cả tên tệp |
| TAR, TAR.GZ, TAR.BZ2, TAR.XZ | Một hoặc nhiều tệp, thư mục | Không |
| GZ, BZ2, XZ | Một tệp | Không |

Với một video MP4 hoặc tệp đã nén, ZIP và 7Z mặc định chọn Store. Mức này chỉ đóng gói. Tự động chọn tối đa 4 luồng hoặc đặt thủ công 1, 2, 4, 6, 8. Một số codec dùng ít luồng hơn mức cho phép. TAR chỉ đóng gói.

## Duyệt và giải nén

**Giải nén thông minh.** Nếu chỉ có một tệp, ứng dụng lưu thẳng tệp và giữ tên gốc. Trên Android 10 trở lên, mặc định là Tải xuống. Nếu có một thư mục gốc, ứng dụng giữ đúng thư mục đó. Nếu có nhiều mục ở cấp gốc, ứng dụng gom chúng vào thư mục theo tên kho. Bật **Tạo thư mục riêng** để đặt tên và luôn tạo thư mục bọc ngoài. Nơi lưu đã chọn được nhớ trong phiên làm việc và có thể đổi bất cứ lúc nào.


Chọn tệp nén rồi chọn **Duyệt nội dung**. Chạm tên thư mục để mở, chạm ô vuông để chọn. **Bỏ chọn** và **Tất cả** áp dụng cho toàn bộ kho. Chọn **Xong** rồi chọn nơi lưu. Để giải nén toàn bộ có thể bỏ qua nút duyệt. RAR chỉ hỗ trợ đọc. Chưa hỗ trợ bộ tệp chia nhiều phần và mở tùy ý tệp nén lồng nhau.

## Dung lượng và giới hạn

- Đã bỏ ngưỡng 16 GiB. Giới hạn thực tế phụ thuộc vào bộ nhớ trống, định dạng, hệ thống tệp và nơi lưu. Bộ duyệt hỗ trợ tối đa 100.000 mục, 48 cấp và 32 MiB văn bản liệt kê. Từ chối tên không an toàn, liên kết và đường dẫn trùng không phân biệt hoa thường.
- Khi nén một tệp không mật khẩu với ZIP, 7Z, GZ, BZ2 hoặc XZ, dữ liệu được đọc theo luồng. ZIP Store và 7Z cần tệp kết quả tạm để ghi có định vị. Nhiều tệp, thư mục, mật khẩu hoặc TAR cần sao chép nguồn. TAR nén cần thêm tệp TAR trung gian.
- Duyệt chỉ đọc danh mục khi có thể. HDZip giữ bản sao kho trong bộ nhớ đệm nếu không đọc được tệp trực tiếp. Các gói TAR nén phải mở lớp TAR. Khi giải nén, ưu tiên ghi thẳng từng tệp. Với hơn 8 tệp, có thể dùng thư mục tạm để tránh giải mã nhiều lần.
- Chỉ dùng với nguồn tin cậy. Kiểm tra dung lượng trống chỉ khả dụng khi nhà cung cấp cho phép. Việc ngắt ứng dụng hoặc tháo ổ bất ngờ có thể để lại tệp dở dang.
- Bản debug có thể dùng khóa khác giữa các lần build. Nếu có xung đột chữ ký, sao lưu dữ liệu cần thiết trước khi gỡ bản cũ.

## Build

Vào Actions → HDZip APK → Run workflow. Tải artifact, giải nén ZIP rồi mở APK từ trình quản lý tệp. Kiểm thử tự động dùng 7zz Linux từ cùng mã nguồn. Cần xác minh riêng trên điện thoại ARM64.

Trên Linux x64 dùng JDK 17, Gradle 8.11.1, SDK 35, Build Tools 35.0.0 và NDK r27c. Thiết lập ANDROID_HOME và ANDROID_NDK_HOME.

```sh
bash scripts/build-7zip.sh
dir="$PWD/app/build/engine/CPP/7zip/Bundles/Alone2"
make -C "$dir" -j4 -f makefile.gcc CFLAGS_WARN_WALL=-Wall
export HDZIP_TEST_ENGINE="$dir/_o/7zz"
gradle testDebugUnitTest assembleDebug
```

## Thành phần bên thứ ba

[7-Zip 26.06, Igor Pavlov](https://github.com/ip7z/7zip/releases/download/26.06/7z2606-src.tar.xz) được biên dịch bằng scripts/build-7zip.sh. Ngày 24/12/2026, HDZip điều chỉnh thuộc tính tệp đầu vào trong Update.cpp để luồng stdin được lưu như tệp thông thường. Giấy phép GNU LGPL 2.1 trở lên, các điều kiện riêng cho unRAR và một số tệp BSD ghi trong License.txt, copying.txt và unRarLicense.txt kèm APK. Không dùng mã bị hạn chế bởi giấy phép unRAR để phát triển bộ nén tương thích RAR.
