# HDZip Android 0.2.0 Beta

Ứng dụng nén ZIP và 7Z, giải nén ZIP, 7Z và RAR trên Android 8 trở lên, CPU ARM64. Dùng 7-Zip 26.06 C++ qua tiến trình 7zz riêng trong vùng dữ liệu của ứng dụng. Không cần quyền Internet hay quyền quản lý toàn bộ tệp.

## Sử dụng

- Chọn **Nén**, chọn ZIP hoặc 7Z, chọn tệp nguồn, nhập mật khẩu nếu cần rồi chọn thư mục lưu. Mật khẩu ZIP dùng ký tự ASCII in được. 7Z hỗ trợ tiếng Việt có dấu và mã hóa tên tệp khi có mật khẩu.
- Chọn **Giải nén**, chọn tệp nén và thư mục lưu. Kết quả nằm trong thư mục riêng. Không hỗ trợ bộ tệp chia nhiều phần.
- Giữ ứng dụng mở. Bộ nhớ trong cần đủ chỗ cho bản sao nguồn và kết quả tạm, cộng thêm chỗ cho bản cuối nếu lưu trên cùng ổ. Giới hạn 16 GiB cho dữ liệu nguồn và kết quả giải nén, tối đa 10.000 mục. Kiểm tra dung lượng trong lúc chạy theo chu kỳ nên có thể vượt ngưỡng tạm thời. Chỉ thử với tệp đáng tin cậy. Nếu hệ thống kết thúc ứng dụng giữa chừng, tệp tạm có thể còn trong bộ nhớ đệm.
- APK dùng khóa debug của máy build. Nếu Android báo xung đột chữ ký, hãy sao lưu dữ liệu cần thiết trước khi gỡ bản cũ và cài lại.

## Build

Trên GitHub vào Actions → HDZip APK → Run workflow. Tải artifact, giải nén ZIP rồi mở APK từ ứng dụng quản lý tệp. Kiểm thử chạy với 7zz Linux từ cùng mã nguồn. Cần kiểm tra riêng trên điện thoại ARM64.

Trên Linux x64 dùng JDK 17, Gradle 8.11.1, SDK 35, Build Tools 35.0.0 và NDK r27c. Thiết lập ANDROID_HOME và ANDROID_NDK_HOME.

```sh
bash scripts/build-7zip.sh
dir="$PWD/app/build/engine/CPP/7zip/Bundles/Alone2"
make -C "$dir" -j4 -f makefile.gcc CFLAGS_WARN_WALL=-Wall
export HDZIP_TEST_ENGINE="$dir/_o/7zz"
gradle testDebugUnitTest assembleDebug
```

## Thành phần bên thứ ba

[7-Zip 26.06, Igor Pavlov](https://github.com/ip7z/7zip/releases/download/26.06/7z2606-src.tar.xz) được biên dịch từ mã nguồn gốc theo scripts/build-7zip.sh. Giấy phép GNU LGPL 2.1 trở lên, các điều kiện riêng cho unRAR và một số tệp BSD được ghi trong License.txt, copying.txt và unRarLicense.txt kèm APK. Không sử dụng phần mã bị hạn chế bởi giấy phép unRAR để phát triển bộ nén tương thích RAR.
