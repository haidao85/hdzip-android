# HDZip Android 0.6.0 Beta

Trình duyệt tệp và kho nén cho Android 8 trở lên, CPU ARM64. HDZip dùng 7-Zip 26.06 C++. Không yêu cầu quyền Internet.

## Mới trong 0.6.0 Beta

- Từ **Mở bằng**, chọn **HDZip** để duyệt hoặc **Giải nén nhanh · HDZip** để tới bước xác nhận nơi lưu. Các lựa chọn phụ thuộc vào loại tệp mà ứng dụng gửi khai báo và quyền đọc đi kèm. Nếu Android hỏi, có thể chọn **Luôn luôn**. Khi nhận tệp ngoài, HDZip ưu tiên Download nếu có quyền quản lý tệp.
- Chọn một hoặc nhiều tệp trong ứng dụng khác rồi **Chia sẻ → Nén bằng HDZip**. Chia sẻ văn bản thuần không tạo tệp.
- Chạm từng kết quả để mở, mở thư mục hoặc chia sẻ kho vừa nén. Chỉ chọn xóa khi giải nén toàn bộ từ tệp cục bộ xác định được. Tùy chọn mặc định tắt, yêu cầu xác nhận khi nhấn **Xong**. Tệp từ ứng dụng khác, tệp chỉ đọc qua bộ chọn Android và kho chỉ giải nén một phần đều được giữ lại.
- **⋮ → Giới thiệu HDZip** hiển thị tác giả, email, phiên bản, số build và giấy phép.

## Sử dụng

- Chọn **Cấp quyền quản lý tệp** và bật quyền cho HDZip để duyệt bộ nhớ dùng chung của máy, kể cả Download. Ứng dụng ghi nhớ vị trí gần nhất. Android vẫn giới hạn các vùng riêng tư. Có thể chỉ chọn thư mục bằng bộ chọn Android, khi đó các thao tác quản lý tệp trực tiếp sẽ bị giới hạn.
- ☰ mở bộ nhớ máy, các vị trí thường dùng và thư mục yêu thích. ↑ lên một cấp. Dùng kính lúp để tìm trong thư mục hiện tại. Có thể đổi danh sách/lưới, sắp xếp, bật tệp ẩn và chọn giao diện sáng/tối.
- Nhấn giữ một mục để mở tác vụ. Đánh dấu ô bên phải để chọn nhiều mục rồi chạm ⋮. Có thể sao chép hoặc cắt, đi tới thư mục khác rồi dán. Khi trùng tên, đổi tên trước khi dán. Xóa là vĩnh viễn, bao gồm nội dung thư mục và tệp ẩn.
- Nén nhanh ZIP/7Z lưu vào thư mục hiện tại, tự đánh số nếu trùng tên. Chọn **Nén…** để đặt tên, nơi lưu, định dạng, mức nén, mật khẩu và số luồng.
- Trong kho nén, chọn một hoặc nhiều mục rồi nhấn Giải nén. Không chọn mục nào để giải nén toàn bộ kho. Mặc định lưu ở thư mục đang duyệt. Khi mở tệp bên ngoài mà chưa chọn thư mục, kết quả một tệp vào Tải xuống trên Android 10 trở lên.
- Giữ ứng dụng mở trong lúc xử lý. Tốc độ và thời gian còn lại là ước tính theo từng giai đoạn.

| Định dạng | Nguồn | Mật khẩu |
| --- | --- | --- |
| ZIP | Một hoặc nhiều tệp, thư mục | AES-256, ký tự ASCII in được |
| 7Z | Một hoặc nhiều tệp, thư mục | Có, ẩn cả tên tệp |
| TAR, TAR.GZ, TAR.BZ2, TAR.XZ | Một hoặc nhiều tệp, thư mục | Không |
| GZ, BZ2, XZ | Một tệp | Không |

Với một video MP4 hoặc tệp đã nén, ZIP và 7Z mặc định chọn Store. Mức này chỉ đóng gói. Tự động chọn tối đa 4 luồng hoặc đặt thủ công 1, 2, 4, 6, 8. Một số codec dùng ít luồng hơn mức cho phép. TAR chỉ đóng gói.

## Dung lượng và giới hạn

- Đã bỏ ngưỡng 16 GiB. Giới hạn thực tế phụ thuộc vào bộ nhớ trống, định dạng, hệ thống tệp và nơi lưu. Bộ duyệt hỗ trợ tối đa 100.000 mục, 48 cấp và 32 MiB văn bản liệt kê. Từ chối tên không an toàn, liên kết và đường dẫn trùng không phân biệt hoa thường.
- Khi nén một tệp không mật khẩu với ZIP, 7Z, GZ, BZ2 hoặc XZ, dữ liệu được đọc theo luồng. ZIP Store và 7Z cần tệp kết quả tạm để ghi có định vị. Nhiều tệp, thư mục, mật khẩu hoặc TAR cần sao chép nguồn. TAR nén cần thêm tệp TAR trung gian.
- Duyệt chỉ đọc danh mục khi có thể. HDZip giữ bản sao kho trong bộ nhớ đệm nếu không đọc được tệp trực tiếp. Các gói TAR nén phải mở lớp TAR. Khi giải nén, ưu tiên ghi thẳng từng tệp. Với hơn 8 tệp, có thể dùng thư mục tạm để tránh giải mã nhiều lần.
- Chỉ dùng với nguồn tin cậy. Kiểm tra dung lượng trống chỉ khả dụng khi nhà cung cấp cho phép. Việc ngắt ứng dụng hoặc tháo ổ bất ngờ có thể để lại tệp dở dang.
- Bản Beta tắt gỡ lỗi và dùng khóa thử nghiệm, có thể khác giữa các lần build. Nếu có xung đột chữ ký, sao lưu dữ liệu cần thiết trước khi gỡ bản cũ.

## Build

Vào Actions → HDZip APK → Run workflow. Tải artifact, giải nén ZIP rồi mở APK từ trình quản lý tệp. Kiểm thử tự động dùng 7zz Linux từ cùng mã nguồn. Cần xác minh riêng trên điện thoại ARM64.

Trên Linux x64 dùng JDK 17, Gradle 8.11.1, SDK 35, Build Tools 35.0.0 và NDK r27c. Thiết lập ANDROID_HOME và ANDROID_NDK_HOME.

```sh
bash scripts/build-7zip.sh
dir="$PWD/app/build/engine/CPP/7zip/Bundles/Alone2"
make -C "$dir" -j4 -f makefile.gcc CFLAGS_WARN_WALL=-Wall
export HDZIP_TEST_ENGINE="$dir/_o/7zz"
gradle testBetaUnitTest assembleBeta
```

## Thành phần bên thứ ba

[7-Zip 26.06, Igor Pavlov](https://github.com/ip7z/7zip/releases/download/26.06/7z2606-src.tar.xz) được biên dịch bằng scripts/build-7zip.sh. Ngày 24/12/2026, HDZip điều chỉnh thuộc tính tệp đầu vào trong Update.cpp để luồng stdin được lưu như tệp thông thường. Giấy phép GNU LGPL 2.1 trở lên, các điều kiện riêng cho unRAR và một số tệp BSD ghi trong License.txt, copying.txt và unRarLicense.txt kèm APK. Không dùng mã bị hạn chế bởi giấy phép unRAR để phát triển bộ nén tương thích RAR.
