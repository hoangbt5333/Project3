# 01 — Bản đồ project và luồng nhận diện

Phạm vi: đọc tĩnh toàn bộ mã nguồn trong `app/src/main` và cấu hình Gradle, chưa chạy trên thiết bị thực; trạng thái “đang dùng” nghĩa là có đường gọi trong mã thực thi, không chứng minh tính đúng hoặc hiệu quả thực nghiệm. Mọi dẫn chứng theo đúng số dòng của file nguồn hiện tại.

## 1. Class và thành phần quan trọng

| Tên | Vai trò | File / dẫn chứng đường gọi | Trạng thái |
|---|---|---|---|
| `MainActivity`, `KioskHomeFragment` | Activity gốc, nhận USB broadcast, điều hướng từ trang chủ sang camera | `app/src/main/java/com/example/testcamera/MainActivity.kt:31`, `:45`, `:216`; `app/src/main/java/com/example/testcamera/KioskHomeFragment.kt:20`, `:35` | Đang dùng |
| `KioskCameraFragment` | Điều phối dual USB camera, ML Kit, quality check, liveness, đăng ký mẫu, nhận diện và UI; `processFaceDetectionFrame` làm analyzer | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:67`, `:1219`, `:1237`, `:1398`, `:1508` | Đang dùng |
| `MultiCameraClient.Camera`, `IPreviewDataCallBack` | Quản lý USB camera A (IR), B (RGB) và nhận callback preview NV21 | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1098`, `:1139`, `:1168`, `:1219` | Đang dùng (thư viện ngoài) |
| `UsbDiagnosticHelper` | Quét thiết bị UVC theo VID/PID (`0x1871`, IR `0xFF90`, RGB `0xFF20`) và kiểm tra quyền USB | `app/src/main/java/com/example/testcamera/util/UsbDiagnosticHelper.kt:30`, `:53`; `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:842`, `:912`, `:1052` | Đang dùng (`isKioskCamera` `:49`, `autoRequestPermissionForUvcDevices` `:82` là code chết) |
| `FaceDetector` / ML Kit | Phát hiện khuôn mặt, bounding box, góc đầu (`headEulerAngle*`) và `trackingId` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:338`, `:348`, `:1261`, `:1304` | Đang dùng |
| `AntiSpoofingEngine` | Liveness hybrid: MiniFASNetV2 TFLite trên RGB (80×80, scale 2.7) + `IrOpticalAnalyzer`; hỗ trợ `HYBRID_AND`, `RGB_ONLY`, `IR_ONLY` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:377`, `:1397`, `:1398`; `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:134`, `:377` | Đang dùng khi model sẵn sàng (overload `classifyLiveness(Bitmap,...)` `:488`, `extractFasCropFromBitmap` `:288`, `getExpandedBox` `:203` chưa nối luồng app) |
| `IrOpticalAnalyzer`, `ParallaxMapper` | Phân tích kênh Y frame IR (mean, stdDev, contrast, satRatio); ánh xạ bbox RGB sang IR theo bề rộng mặt | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:395`; `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1319`; `app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:33`, `:45`; `app/src/main/java/com/example/testcamera/util/ParallaxMapper.kt:11`, `:25` | Đang dùng (`IrMetrics.toTelemetryString` tại `IrOpticalAnalyzer.kt:17` là code chết) |
| `FaceNetModel` | Nạp `mobilefacenet.tflite`, trích xuất embedding 192 chiều và L2-normalize | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:360`, `:1475`, `:1842`; `app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:13`, `:52` | Đang dùng (`extractFallbackEmbedding` `:108` là code chết) |
| `NV21ToBitmapConverter` | Crop mặt 1:1 kèm padding từ NV21 và scale về 112×112 cho FaceNet | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1473`, `:1831`; `app/src/main/java/com/example/testcamera/util/NV21ToBitmapConverter.kt:10`, `:26` | Đang dùng (`convertNv21ToBitmap` `:12` là code chết) |
| `UserFaceRepository` | Lưu embedding vào `registered_faces.json`; so khớp cosine với ngưỡng và margin | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:298`, `:1487`, `:1858`; `app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:40`, `:226` | Đang dùng (`findUserByName` `:164`, `resetDatabase` `:212` là code chết) |
| `AccountRepository`, `StudentRepository`, `KioskSessionManager` | Tra tài khoản theo ID, kiểm tra trạng thái `ACTIVE`/`DISABLED`, quản lý phiên và timeout 90s | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1900`, `:1912`, `:1963`; `app/src/main/java/com/example/testcamera/data/AccountRepository.kt:3`, `:74`; `app/src/main/java/com/example/testcamera/data/KioskSessionManager.kt:6`, `:60` | Đang dùng |
| `FaceOverlayView`, `StudentProfileFragment`, `StudentTranscriptFragment`, `GradeRepository`, `TranscriptAdapter`, `KioskServicePlaceholderFragment` | Vẽ bbox trên preview A/B; màn hình hồ sơ, bảng điểm và dịch vụ sau đăng nhập | `app/src/main/java/com/example/testcamera/ui/FaceOverlayView.kt:14`; `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1311`, `:1321`, `:1973`; `app/src/main/java/com/example/testcamera/StudentProfileFragment.kt:12`, `:46`; `app/src/main/java/com/example/testcamera/StudentTranscriptFragment.kt:15`; `app/src/main/java/com/example/testcamera/KioskServicePlaceholderFragment.kt:12` | Đang dùng |
| `AdminDashboardFragment`, `AdminPinManager`, `KioskLockManager`, `KioskDeviceAdminReceiver` | Bảng điều khiển Admin/Tech, xác thực PIN quản trị, Lock Task Mode / chặn nút Back | `app/src/main/java/com/example/testcamera/AdminDashboardFragment.kt:30`; `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1976`; `app/src/main/java/com/example/testcamera/data/AdminPinManager.kt:20`; `app/src/main/java/com/example/testcamera/kiosk/KioskLockManager.kt:28`; `app/src/main/java/com/example/testcamera/KioskDeviceAdminReceiver.kt:12` | Đang dùng |
| `LivenessBenchmarkLogger` | Ghi mẫu liveness ra `liveness_benchmark.csv` và tính APCER/BPCER/ACER khi bật recording | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:376`, `:520`, `:1414`; `app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:130`, `:262` | Đang dùng có điều kiện (`LivenessResult.toCsvRow` tại `AntiSpoofingEngine.kt:94` chỉ dùng trong unit test `AntiSpoofingEngineTest.kt:206`) |
| `KioskCameraFragment.latestIrMetrics` | Trường dự định lưu IR metrics | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:130`, `:1269`, `:2112` | Chưa nối: chỉ khai báo và reset `null`, không gán hay đọc; IR metrics đi qua `LivenessResult` (`:1409`) |

## 2. Thư viện và phiên bản chính

| Thành phần | Phiên bản / tình trạng | Dẫn chứng |
|---|---|---|
| AndroidUSBCamera (`libausbc`, `libnative`, `libuvc`) | `3.2.7` (kèm `com.serenegiant.usb.USBMonitor`); camera thực tế dùng USB preview callback | `app/build.gradle.kts:64-66`; `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:54-60`, `:1219-1226` |
| CameraX / Camera2 | Không khai báo dependency CameraX và không gọi API `android.hardware.camera2` trong mã app; không có phiên bản trực tiếp để báo | `app/build.gradle.kts:53-75`; `gradle/libs.versions.toml:12-20` |
| ML Kit Face Detection (`com.google.mlkit:face-detection`) | `16.1.7` | `app/build.gradle.kts:69` |
| TensorFlow Lite (`org.tensorflow:tensorflow-lite`) | `2.16.1` | `app/build.gradle.kts:72` |
| Model nhận diện (`mobilefacenet.tflite`) | Có trong assets (5,233,552 bytes); input 112×112 RGB, embedding 192; không khai báo phiên bản model | `app/src/main/assets/mobilefacenet.tflite`; `app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:15-17` |
| Model liveness (`silentface.tflite`) | Có trong assets (1,850,744 bytes); input 80×80 NCHW BGR, scale 2.7; không khai báo phiên bản model | `app/src/main/assets/silentface.tflite`; `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:140-143`, `:319-322` |
| Android Gradle Plugin / Android SDK | AGP `9.4.1`; `compileSdk = 37`, `targetSdk = 37`, `minSdk = 24` | `gradle/libs.versions.toml:2`; `app/build.gradle.kts:7-14` |

## 3. Sequence diagram — một lượt nhận diện từ camera đến UI

Thứ tự thực thi thực tế trong code là **ML Kit -> quality check -> liveness -> FaceNet -> so khớp** (liveness chạy trước FaceNet, không phải ngược lại). Cần nhiều frame đạt chuẩn liên tiếp (`REQUIRED_LIVENESS_FRAMES = 3`, cách nhau ≥ `200ms`; rồi `REQUIRED_CONSECUTIVE_MATCHES = 3`), không quyết định trên một frame đơn lẻ (`app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:78-84`, `:1389-1436`, `:1468-1509`, `:1885-1986`).

```mermaid
sequenceDiagram
    participant IR as USB Camera A (IR)
    participant RGB as USB Camera B (RGB)
    participant A as KioskCameraFragment analyzer
    participant ML as ML Kit FaceDetector
    participant L as AntiSpoofingEngine (IR + MiniFASNet)
    participant F as FaceNetModel
    participant R as UserFaceRepository + AccountRepository
    participant UI as UI / KioskSessionManager

    loop Preview liên tục
        IR->>A: onPreviewData -> lưu bản sao IR + timestamp
        RGB->>A: onPreviewData -> processFaceDetectionFrame(nv21)
        A->>ML: process(InputImage NV21)
        ML-->>A: faces, boundingBox, headEulerAngle, trackingId
        A->>UI: cập nhật FaceOverlayView, kiểm tra size/pose/clipping & đổi trackingId
        alt Mặt đạt chuẩn & !isLivenessVerified & hết cooldown
            alt AntiSpoofingEngine sẵn sàng
                A->>L: classifyLiveness(rgbNv21, rgbBox, irNv21, irBox, deltaMs)
                L->>L: IrOpticalAnalyzer (kênh Y) + MiniFASNetV2 (crop 2.7x -> 80x80)
                L-->>A: LivenessResult (theo mode HYBRID_AND / RGB_ONLY / IR_ONLY)
                A->>UI: cập nhật telemetry / streak liveness hoặc LIVENESS_FAILED + cooldown
            else Engine null hoặc model chưa sẵn sàng
                A->>A: đặt isLivenessVerified = true (fail-open)
            end
        end
        alt isLivenessVerified & auto verification bật & DB khác rỗng
            A->>F: NV21ToBitmapConverter.cropFaceBitmap -> extractEmbedding
            F-->>A: embedding 192 chiều (L2-normalized)
            A->>R: findBestMatch(embedding, threshold=0.70, minMargin=0.08)
            R-->>A: FaceMatchResult hoặc null
            A->>UI: cập nhật VERIFYING (streak < 3) hoặc UNRECOGNIZED
        end
    end
    alt Đủ 3 match liên tiếp -> tra AccountRepository
        alt Tài khoản ACTIVE (chế độ SV)
            A->>UI: SUCCESS -> startSession(account) -> sau 1000ms mở Profile/Admin
        else Tài khoản DISABLED
            A->>UI: ACCOUNT_DISABLED + dialog cảnh báo
        end
    end
```

- Khi `faces.isEmpty()` hoặc `!isQualityOk` hoặc đổi `trackingId`, hệ thống reset `livenessPassStreak`, `isLivenessVerified` và streak nhận diện (`app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1266-1281`, `:1324-1332`, `:1346-1352`).
- Mặc định `LivenessMode.HYBRID_AND` yêu cầu `irPass && rgbFasPass` và `deltaTimestampMs <= 350L` (`app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:137`, `:394`, `:430-453`); ở frame thứ 3 liên tiếp pass liveness, `isLivenessVerified` trở thành `true` và đi thẳng xuống bước Enrollment/Verification ngay trong lần callback đó (`app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1430-1436`, `:1469-1509`).
- **Nhánh ngoại lệ quan trọng:** nếu `antiSpoofingEngine == null` hoặc `!fas.isModelReady()`, code gán `isLivenessVerified = true` rồi cho phép đi tiếp sang nhận diện (không fail-closed) (`app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1396-1398`, `:1458-1461`, `:1507-1508`).
- Trong chế độ `TECH_DIAGNOSTICS`, khi nhận diện thành công hệ thống giữ nguyên màn hình chẩn đoán và không tạo session mới (`app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1951-1956`).

## 4. Thread / coroutine theo từng bước

Mã nguồn trong `app/src/main` **không sử dụng Kotlin Coroutines** (`launch`/`async`/`Dispatchers`) ở bất kỳ bước nào.

| Bước | Thread / cơ chế thực thi | Dẫn chứng |
|---|---|---|
| Khởi tạo Fragment, Repository, ML Kit và nạp 2 model TFLite | Main thread trong `onViewCreated` (gọi đồng bộ, không offload sang worker thread) | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:292-320`, `:360`, `:377` |
| Nhận frame IR (`IPreviewDataCallBack`) | Thread callback do thư viện AndroidUSBCamera gọi (`data.clone()` lưu vào `@Volatile latestIrFrameBytes`). **Cần xác nhận:** tên thread và tính tuần tự của callback trên phiên bản thư viện/thiết bị thực tế. | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:126-127`, `:1139-1147` |
| Nhận frame RGB & gọi ML Kit `detector.process(inputImage)` | Thực thi trực tiếp trên thread callback RGB của AndroidUSBCamera (`processFaceDetectionFrame`); ML Kit chạy suy luận bất đồng bộ trên thread nội bộ của thư viện (app không truyền custom `Executor`) | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1219-1226`, `:1237-1262` |
| Xử lý kết quả ML Kit, chọn mặt, overlay, quality check, ánh xạ `ParallaxMapper` | Chuyển toàn bộ vào `activity?.runOnUiThread { ... }` (Main thread) | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1264-1369` |
| Liveness (`IrOpticalAnalyzer` + JPEG crop + MiniFASNetV2 TFLite) | Gọi đồng bộ bên trong khối `runOnUiThread` (Main thread). TFLite `Interpreter` cấu hình `setNumThreads(2)` cho tác vụ nội bộ nhưng caller vẫn block Main thread | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1398-1408`; `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:218`, `:356-371` |
| Ghi benchmark CSV (khi `isRecording == true`) | Gọi đồng bộ trên Main thread, ghi đĩa bằng `FileWriter` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1414-1418`; `app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:262`, `:302-315` |
| FaceNet (JPEG crop + MobileFaceNet TFLite) & `UserFaceRepository.findBestMatch` | Gọi đồng bộ bên trong khối `runOnUiThread` (Main thread). TFLite `Interpreter` cấu hình `setNumThreads(4)` nội bộ; `findBestMatch` duyệt tuyến tính trên Main thread | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1473-1476`, `:1508`, `:1831-1859`; `app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:29`, `:52-85`; `app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:226-252` |
| Cập nhật UI, timer idle/FPS/session và điều hướng chuyển màn hình | Main thread; `Handler(Looper.getMainLooper())` (`mainHandler` trong Fragment và `handler` trong `KioskSessionManager`) | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:221`, `:265-281`, `:1967-1986`; `app/src/main/java/com/example/testcamera/data/KioskSessionManager.kt:30` |
| ML Kit failure / completion listener | Failure đẩy về Main thread qua `runOnUiThread`; completion đặt `isProcessingFaceFrame.set(false)` trên callback thread của ML Kit | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1515-1524` |

**Số liệu hiệu năng (latency, FPS thực tế):** Chưa có số liệu đo được từ phân tích tĩnh. Cách đo: chạy trên thiết bị kiosk thật ở chế độ `TECH_DIAGNOSTICS` với `LivenessBenchmarkLogger` để thu `latency_ms` từng frame (`AntiSpoofingEngine`), đọc `fpsA`/`fpsB`/`faceDetectFps` (`KioskCameraFragment.kt:265-278`), và dùng Android Studio Profiler / `StrictMode` để đo thời gian block Main thread cho toàn bộ chu kỳ `runOnUiThread` (liveness + JPEG crop + FaceNet).
