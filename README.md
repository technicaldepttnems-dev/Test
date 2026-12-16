# Repi BLE Test

App Android (Kotlin, không phụ thuộc AndroidX) để test kết nối Bluetooth Low Energy với đồng hồ Repi.

## Chức năng
- Quét BLE, lọc theo tên/MAC, sắp theo cường độ tín hiệu
- Kết nối GATT, liệt kê toàn bộ service + characteristic (kèm thuộc tính R/W/WNR/N/I)
- Đọc / Ghi hex / Bật-tắt Notify trên characteristic bất kỳ
- Nút nhanh: pin (0x2A19), nhịp tim (0x2A37), tên thiết bị (0x2A00)
- Log có timestamp, nút Sao chép log

## Build APK

### Cách 1: Android Studio
1. Mở thư mục `RepiBleTest` bằng Android Studio (bản mới), chờ Gradle sync.
2. Cắm điện thoại (bật USB debugging) và bấm Run, hoặc `Build > Build APK(s)`.
3. APK nằm ở `app/build/outputs/apk/debug/app-debug.apk`.

### Cách 2: Dòng lệnh (đã cài Android SDK, JDK 17)
```
./gradlew assembleDebug
```

### Cách 3: GitHub Actions (không cần cài gì)
Đẩy thư mục này lên một repo GitHub, vào tab Actions, chạy workflow "Build APK",
tải file `RepiBleTest-debug-apk` ở phần Artifacts.

## Cách test
1. Bật Bluetooth trên điện thoại, đồng hồ để ở chế độ có thể kết nối.
2. Mở app, cấp quyền, bấm **Quét**, gõ "repi" vào ô lọc nếu cần.
3. Chạm vào đồng hồ trong danh sách để kết nối.
4. Xem log liệt kê service/characteristic, thử các nút nhanh hoặc đọc/ghi/notify.
