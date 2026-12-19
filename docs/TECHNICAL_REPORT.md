# BÁO CÁO KỸ THUẬT HỆ THỐNG KIOSK NHẬN DIỆN KHUÔN MẶT

Tài liệu mô tả đúng trạng thái mã nguồn hiện tại. Mọi khẳng định kiến trúc và hành vi đều có dẫn chứng `đường/dẫn:từ-dòng-đến-dòng`.

## 1. Tổng quan hệ thống

### 1.1 Mục tiêu
Ứng dụng Android kiosk cung cấp ba chế độ chính: xác thực sinh viên bằng khuôn mặt; đăng ký/cập nhật embedding khuôn mặt; chẩn đoán kỹ thuật hai camera. Sau xác thực thành công, sinh viên được chuyển tới trang dịch vụ/bảng điểm, trong khi tài khoản quản trị hoặc kỹ thuật được chuyển tới bảng điều khiển quản trị: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1931), [StudentProfileFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/StudentProfileFragment.kt:20), [AdminDashboardFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/AdminDashboardFragment.kt:30).

### 1.2 Môi trường Android
- `namespace`: `com.example.testcamera`; `compileSdk=37`; `minSdk=24`; `targetSdk=37`; `versionName=1.0`: [app/build.gradle.kts](/c:/Users/hoang/Desktop/New%20folder/Project3/app/build.gradle.kts:1).
- Ứng dụng yêu cầu quyền camera và hỗ trợ thiết bị USB host; Camera không bắt buộc trong manifest, USB host không bắt buộc: [AndroidManifest.xml](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/AndroidManifest.xml:9).
- `MainActivity` yêu cầu quyền `CAMERA`, kích hoạt chế độ kiosk immersive và giữ màn hình bật: [MainActivity.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/MainActivity.kt:65), [MainActivity.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/MainActivity.kt:101).
- Thiết bị kiosk vật lý, độ phân giải sensor thực tế và phiên bản Android chạy trên thiết bị chưa được ghi trong dự án; cần xác nhận.

### 1.3 Thư viện chính
- AndroidX AppCompat/Activity/ConstraintLayout/Material: [app/build.gradle.kts](/c:/Users/hoang/Desktop/New%20folder/Project3/app/build.gradle.kts:24).
- AndroidUSBCamera `3.2.7` cho nhiều camera UVC: [app/build.gradle.kts](/c:/Users/hoang/Desktop/New%20folder/Project3/app/build.gradle.kts:49).
- ML Kit Face Detection `16.1.7`: [app/build.gradle.kts](/c:/Users/hoang/Desktop/New%20folder/Project3/app/build.gradle.kts:52).
- TensorFlow Lite `2.16.1`: [app/build.gradle.kts](/c:/Users/hoang/Desktop/New%20folder/Project3/app/build.gradle.kts:55).
- Model nhận diện: `assets/mobilefacenet.tflite`; model liveness: `assets/silentface.tflite`; cả hai được khai báo không nén: [app/build.gradle.kts](/c:/Users/hoang/Desktop/New%20folder/Project3/app/build.gradle.kts:36), [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:10), [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:126).

### 1.4 Cấu trúc thư mục tóm tắt
- `app/src/main/java/com/example/testcamera/`: Activity, Fragment, adapter và giao diện.
- `data/`: tài khoản, sinh viên, repository embedding và quản lý phiên.
- `ml/`: FaceNet, AntiSpoofingEngine, logger benchmark.
- `util/`: phân tích IR, ánh xạ parallax, chuyển đổi NV21 sang Bitmap, chẩn đoán USB.
- `res/layout/`, `res/drawable/`, `res/values/`: giao diện.
- `assets/`: hai file TFLite.
- `src/test/java/`: unit test JVM.

## 2. Kiến trúc tổng thể

```mermaid
flowchart LR
    UVC["Hai camera UVC USB"] -->|"A: IR NV21"| IR["IR preview callback"]
    UVC -->|"B: RGB NV21"| RGB["KioskCameraFragment"]
    RGB --> MLKIT["ML Kit Face Detection"]
    MLKIT -->|"BoundingBox + trackingId"| PIPE["Liveness + Recognition Pipeline"]
    IR --> PIPE
    PIPE --> FAS["AntiSpoofingEngine / silentface.tflite"]
    PIPE --> FACENET["FaceNetModel / mobilefacenet.tflite"]
    FACENET --> REPO["UserFaceRepository / JSON"]
    REPO --> ACCOUNT["AccountRepository"]
    ACCOUNT --> UI["Student Profile / Admin Dashboard"]
```

Sơ đồ trên chỉ mô tả luồng thực tế trong code. Camera A/B được mở bởi `MultiCameraClient`; B gửi frame vào ML Kit; kết quả được gom trong `KioskCameraFragment`: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1080).

| Tên class | Vai trò | File | Trạng thái |
|---|---|---|---|
| `MainActivity` | Activity gốc, quyền, USB broadcast, điều hướng Fragment | `app/src/main/java/com/example/testcamera/MainActivity.kt` | Đang dùng |
| `KioskCameraFragment` | Điều phối camera, ML Kit, liveness, nhận diện, đăng ký | `.../KioskCameraFragment.kt` | Đang dùng |
| `FaceNetModel` | Nạp và chạy `mobilefacenet.tflite` | `.../ml/FaceNetModel.kt` | Đang dùng |
| `AntiSpoofingEngine` | MiniFASNet RGB và kết hợp IR | `.../ml/AntiSpoofingEngine.kt` | Đang dùng |
| `IrOpticalAnalyzer` | Phân tích luma IR theo hộp khuôn mặt | `.../util/IrOpticalAnalyzer.kt` | Đang dùng |
| `ParallaxMapper` | Ánh xạ hộp RGB sang tọa độ IR | `.../util/ParallaxMapper.kt` | Đang dùng |
| `UserFaceRepository` | Lưu và so khớp embedding JSON | `.../data/UserFaceRepository.kt` | Đang dùng |
| `AccountRepository` | Danh sách tài khoản/RBAC nội bộ | `.../data/AccountRepository.kt` | Đang dùng, dữ liệu mẫu |
| `StudentRepository` | 12 bản ghi sinh viên mẫu | `.../data/StudentRepository.kt` | Đang dùng |
| `LivenessBenchmarkLogger` | Ghi CSV và tính APCER/BPCER/ACER | `.../ml/LivenessBenchmarkLogger.kt` | Đang dùng khi bật ghi |
| `NAV graph/XML navigation` | Điều hướng bằng Navigation Component | Không có tệp nav graph trong project | Không sử dụng |

## 3. Luồng camera

### 3.1 Nhận diện và mở hai camera
- Camera IR được phân loại theo PID `0xFF90`; Camera RGB theo PID `0xFF20`; cả hai yêu cầu cùng vendor `0x1871`: [UsbDiagnosticHelper.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/UsbDiagnosticHelper.kt:18).
- Khi thiết bị chưa phân loại được, code ưu tiên gán thiết bị UVC đầu tiên cho IR, thiết bị thứ hai cho RGB: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:975).
- Camera A và B đều yêu cầu preview `640x480`: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1139), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1218).
- Camera A lưu frame IR theo callback bằng `data.clone()` và timestamp `elapsedRealtime()`; Camera B gọi pipeline ML Kit trên frame callback: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1114).
- Thực tế có ba tầng xử lý:
  1. Callback preview Camera A/B.
  2. Callback Camera B clone NV21 và gọi ML Kit.
  3. Thành công ML Kit chạy trên `main looper` để cập nhật UI.

### 3.2 Đầu ra frame và backpressure
- Code giả định RGB là `NV21` và tạo `InputImage` bằng `IMAGE_FORMAT_NV21`, không đọc/biến đổi định dạng từ callback: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1230).
- `AtomicBoolean.isProcessingFaceFrame` ngăn callback mới bắt đầu nếu pipeline trước chưa hoàn thành; frame trùng được bỏ thay vì xếp hàng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1232), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1516).
- Không có số frame target hoặc fps cấu hình; fps A/B/ML Kit chỉ là số đếm hiển thị mỗi giây: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:264).
- Không có row stride cấu hình riêng; IR analyzer mặc định `rowStride=width`: [IrOpticalAnalyzer.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:44).

### 3.3 Ghép RGB/IR và biến đổi
- Ghép theo timestamp chỉ là kiểm tra độ lệch tối đa trong `AntiSpoofingEngine`; ngưỡng tuyệt đối `350ms`: [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:370).
- Định nghĩa độ lệch là `abs(rgbTimestamp - latestIrTimestamp)`: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1294).
- Ánh xạ parallax tính `deltaX = paramA * faceWidth + paramB`, `deltaY=0`, đồng thời tùy chọn lật gương; tham số mặc định `paramA=0.15`, `paramB=-20`, `deltaY=0`, `scale=1.0`, `isMirrored=false`: [ParallaxMapper.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/ParallaxMapper.kt:12).
- Không có phép đồng bộ timestamp phần cứng giữa hai camera, không có calibration matrix/undistortion và không có phép lật/rotate RGB trước ML Kit; `InputImage` tạo với góc xoay `0`: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1245).

## 4. Pipeline nhận diện danh tính

### 4.1 Phát hiện mặt
- ML Kit dùng `PERFORMANCE_MODE_FAST`, không landmark, không classification, không contour, nhưng bật tracking, kích thước mặt tối thiểu `0.15` (tỷ lệ tương đối theo cấu hình ML Kit): [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:340).
- Khi nhiều mặt, code chọn mặt có diện tích lớn nhất nhưng điều chỉnh bằng khoảng cách tới tâm màn hình: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1284).
- Kiểm tra chất lượng: rộng/cao ít nhất `90px`, yaw/pitch/roll không vượt `18°`, không bị clip bằng biên `4px`: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1316).

### 4.2 Crop và tiền xử lý
- Crop nhận diện tạo crop vuông, padding `20%`, resize `112x112`; lấy cạnh vuông theo cạnh lớn hơn và dịch hộp khi chạm biên: [NV21ToBitmapConverter.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/NV21ToBitmapConverter.kt:24).
- Bitmap được upscale/downscale bằng bilinear khi model yêu cầu; pixel RGB được chuẩn hóa `(pixel-127.5)/128`, kênh thứ tự R/G/B: [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:45), [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:78).
- Cột `EMBEDDING_SIZE=192`; đầu ra TFLite được L2 normalize trước lưu/so khớp: [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:10), [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:95).

### 4.3 Model và so khớp
- `mobilefacenet.tflite` là model thật được nạp từ assets bằng `Interpreter`; model được cấu hình 4 thread: [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:20).
- Nếu không nạp được model, `extractEmbedding()` trả về `FloatArray(0)` thay vì chạy model: [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:34). Phương thức fallback `extractFallbackEmbedding()` tồn tại nhưng không được gọi trong luồng chạy; không coi là model thay thế đang hoạt động.
- Metric là cosine similarity; vector cùng chiều được dot/norm, kết quả bị clamp `[-1,1]`: [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:248).
- Xác thực cần 3 frame trùng cùng `studentId` trong khoảng `1200ms`; điểm lưu là trung bình similarity của streak: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:64), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1843).

| Mục | Giá trị/logic | Dẫn chứng |
|---|---|---|
| Metric | Cosine similarity | [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:248) |
| Chiều vector | 192 | [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:34) |
| Ngưỡng top-1 | `0.70` | [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:31) |
| Margin tối thiểu | `0.08` khi DB có hơn 1 người | [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:31) |
| Kiểm tra margin | Top1-Top2; khi <=1 người margin mặc định `1.0` và không kiểm tra | [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:154) |
| Không có khớp | Trả `null`, UI chuyển `UNRECOGNIZED` | [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:142), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1958) |
| DB rỗng | Không chạy so khớp, ghi log không có sinh viên đăng ký | [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1792) |

## 5. Pipeline liveness (anti-spoofing)
- Model RGB thật `silentface.tflite` được nạp bằng TFLite; crop 2.7 lần bounding box, resize `80x80`; tensor `NCHW [1,3,80,80]`, kênh BGR, float `[0,255]` không chia 255: [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:240), [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:321).
- Output 3 lớp: Print 2D, Real Face, Screen/3D Mask. RGB vượt qua nếu predicted `REAL_FACE` và real score >= `0.70`: [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:385), [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:110).
- IR phân tích Y luma: mean face >=18, contrast >=1.15, saturation <=20%, stddev >=4.0: [IrOpticalAnalyzer.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:20).
- Mode mặc định `HYBRID_AND` yêu cầu IR pass AND RGB pass AND timestamp lệch <=350ms: [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:371), [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:430).
- Có 3 mode thử nghiệm: `HYBRID_AND`, `RGB_ONLY`, `IR_ONLY`; người dùng kỹ thuật có thể đổi qua nút UI: [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:32), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:482).
- Temporal voting yêu cầu 3 frame liveness liên tiếp, lấy mẫu cách nhau 200ms: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:77), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1384).
- Cooldown sau spoof fail lần 1/2/3+ là 2.5/5/15 giây: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1428).
- Khi đổi trackingId, liveness được reset và streak nhận diện được reset: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1312).

## 6. State machine của kiosk

```mermaid
stateDiagram-v2
    [*] --> CAMERA_CONNECTING
    CAMERA_CONNECTING --> IDLE: Camera B OPENED
    IDLE --> DETECTING: Chất lượng khuôn mặt đạt
    DETECTING --> CHECKING_LIVENESS: Bắt đầu 3 mẫu liveness
    CHECKING_LIVENESS --> DETECTING: Chờ khoảng mẫu tiếp theo
    CHECKING_LIVENESS --> LIVENESS_FAILED: Spoof/IR fail/cooldown
    LIVENESS_FAILED --> CHECKING_LIVENESS: Hết cooldown
    DETECTING --> VERIFYING: Liveness pass và bắt đầu match
    VERIFYING --> SUCCESS: 3 frame match cùng ID
    VERIFYING --> UNRECOGNIZED: Top1 không đạt ngưỡng/margin
    UNRECOGNIZED --> IDLE: Tự reset sau 4500ms
    SUCCESS --> StudentProfile: Student
    SUCCESS --> AdminDashboard: Admin/Technician
    VERIFYING --> ACCOUNT_DISABLED: Tài khoản disabled
    ACCOUNT_DISABLED --> IDLE: Đóng popup sau cooldown
```

| Trạng thái | Điều kiện vào | Điều kiện ra | Hành động UI | Reset |
|---|---|---|---|---|
| `CAMERA_CONNECTING` | Khởi tạo hoặc camera CLOSE/ERROR | Camera B OPENED | Kết nối camera | `onCameraState` |
| `IDLE` | Camera mở; không mặt; retry/reset 4.5s | Có mặt đạt chất lượng | Chờ xác thực | `setVerificationState(IDLE)` |
| `DETECTING` | Có mặt đạt size/pose/boundary | Liveness hoặc verifying | Hiển thị mặt đạt chuẩn | Reset streak |
| `CHECKING_LIVENESS` | 3 frame cần thu thập | 3 pass; 1 fail; mất mặt | Thanh tiến trình liveness | Tracking change/no face |
| `LIVENESS_FAILED` | IR/RGB không pass | Cooldown hết hoặc retry | Cảnh báo nhìn thẳng | Cooldown state |
| `VERIFYING` | Liveness pass và DB không rỗng | 3 match hoặc no match | Thanh tiến trình 3 streak | Timeout streak 1.2s |
| `SUCCESS` | Match + account active | Điều hướng sau 1 giây | Banner thành công | Reset liveness/streak trước điều hướng |
| `UNRECOGNIZED` | No match/embedding fail/no account | Tự reset 4.5 giây hoặc retry | Cảnh báo và nút retry | Runnable reset |
| `ACCOUNT_DISABLED` | Account status disabled | Đóng popup/cooldown | Dialog không thể dismiss ngoài hệ thống | 4 giây sau khi bấm xác nhận; cooldown ở `disabledAccountCooldownUntil` |

Tài liệu state dựa enum và chuyển đổi: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:68), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:711).

- Idle camera 45 giây: nếu student verification, không điều hướng, không phiên active, quay về home: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:225).
- Phiên hoạt động 90 giây: cản trở không thao tác, cảnh báo tại 15 giây còn lại: [KioskSessionManager.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/KioskSessionManager.kt:4).

## 7. Quản lý dữ liệu và đăng ký người dùng
- Dữ liệu sinh viên hiện là danh sách hard-coded trong `StudentRepository` gồm 12 sinh viên: [StudentRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/StudentRepository.kt:5).
- `AccountRepository` tạo tài khoản admin/technician và đồng bộ sinh viên vào bộ nhớ; không tải/persist tài khoản từ DB ngoài: [AccountRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/AccountRepository.kt:3).
- Embedding lưu plaintext JSON tại `context.filesDir/registered_faces.json`, gồm `studentId`, `id`, `name`, `timestamp`, mảng 192 float: [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:29), [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:101).
- Không có mã hóa embedding, khóa, keystore, server hoặc DB SQL; không lưu ảnh mặt trong đăng ký. Crop là bitmap tạm và được recycle sau khi trích embedding: [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:127), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1460).
- Đăng ký thu tối đa 3 mẫu sau khi đã vượt liveness; timeout `8000ms` có thể lưu số mẫu đã thu thay vì bắt buộc đủ 3: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:82), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1658).
- Embedding trung bình được tính bằng trung bình từng tọa độ rồi L2 normalize: [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:301).
- Trùng ID sẽ yêu cầu cập nhật; trùng embedding theo ngưỡng `0.75` có lựa chọn cập nhật tài khoản cũ hoặc liên kết tài khoản mới: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1700).
- Xóa toàn bộ file JSON khi người dùng xác nhận trong UI kỹ thuật: [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:200), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1971).

## 8. Giao diện và điều hướng
- `MainActivity` thay Fragment bằng `fragmentContainer`, không dùng navigation graph: [MainActivity.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/MainActivity.kt:145).
- Home vào camera student: [KioskHomeFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskHomeFragment.kt:42).
- Student profile chỉ mở sau 3 streak match và account student active: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1843), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1931).
- Admin/Technician đi tới `AdminDashboardFragment`; technician và admin đều cần phiên active + role: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1943), [AdminDashboardFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/AdminDashboardFragment.kt:30).
- Không phải cứ phát hiện mặt là điều hướng: bước success yêu cầu liveness, match, streak và tài khoản active.
- Phiên hết hạn 90 giây kích hoạt listener kết thúc và quay về Home tại nhiều màn hình: [KioskSessionManager.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/KioskSessionManager.kt:36), [MainActivity.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/MainActivity.kt:117).

## 9. Đa luồng và hiệu năng
- Camera callbacks chạy trên callback library; chỉ dữ liệu IR được clone, không chạy `runOnUiThread` riêng trong callback A: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1114).
- Camera B clone NV21 rồi ML Kit xử lý; kết quả thành công chạy `activity.runOnUiThread`; TFLite liveness/FaceNet chạy trong listener đó, tức chủ yếu trên UI thread: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1245), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1254).
- AntiSpoofing synchronizes Interpreter bằng `interpreterLock`; FaceNet không có lock riêng và giao tiếp một Interpreter: [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:220), [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:20).
- Frame RGB giữ clone; crop bitmap tạo bitmap tạm và recycle crop sau inference. IR cũng lưu frame clone mới nhất: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1120), [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:58).
- Điểm có thể tắc nghẽn: JPEG compress/crop mỗi frame liveness, ML Kit success listener, TFLite đồng bộ trên UI, hai giải mã bitmap cho crop nhận diện/liveness.
- Không có số latency thực tế; logger ghi `inferenceTimeMs` cho từng liveness, fps và số đếm được hiển thị trong kỹ thuật. Không biết xác suất hệ thống ngoài benchmark.

## 10. Cấu hình và ngưỡng

| Tên | Giá trị | File:dòng | Ý nghĩa | Trùng/ghi đè |
|---|---:|---|---|---|
| Preview size | 640x480 | `KioskCameraFragment.kt:1142`, `:1221` | Preview cả hai UVC | Không |
| ML Kit performance | FAST | `KioskCameraFragment.kt:341` | Ưu tiên tốc độ | Không |
| Min face size ML Kit | 0.15 | `KioskCameraFragment.kt:345` | Ngưỡng nội bộ tỷ lệ | Không |
| Face quality pixel | 90 | `KioskCameraFragment.kt:75` | Kích thước bbox tối thiểu | Có crop nhận diện 40px ở `NV21ToBitmapConverter.kt:31` |
| Head pose | 18° | `KioskCameraFragment.kt:76` | Yaw/pitch/roll | Không |
| Boundary margin | 4px | `KioskCameraFragment.kt:1321` | Không clip mặt | Không |
| Match streak | 3 frame | `KioskCameraFragment.kt:72` | Bỏ phiếu nhận diện | Không |
| Match streak timeout | 1200ms | `KioskCameraFragment.kt:73` | Reset streak | Không |
| Match threshold | 0.70 | `UserFaceRepository.kt:31` | Cosine top1 | Test có dùng 0.65 trong unit test, chỉ test |
| Margin | 0.08 | `UserFaceRepository.kt:31` | Top1-Top2 | Không áp dụng DB <=1 |
| Enrollment samples | 3 | `KioskCameraFragment.kt:81` | Tối đa mẫu lưu trung bình | Timeout có thể lưu ít mẫu |
| Liveness samples | 3 | `KioskCameraFragment.kt:83` | Temporal voting | Không |
| Liveness interval | 200ms | `KioskCameraFragment.kt:84` | Khoảng lấy mẫu | Không |
| Camera idle | 45,000ms | `KioskCameraFragment.kt:86` | Camera home state | Chỉ student no-session |
| Unrecognized reset | 4500ms | `KioskCameraFragment.kt:87` | Tự reset IDLE | Không |
| Enrollment timeout | 8000ms | `KioskCameraFragment.kt:88` | Kết thúc đăng ký | Có lưu mẫu hiện có |
| IR timestamp tolerance | 350ms | `AntiSpoofingEngine.kt:370` | Ghép RGB/IR | Không |
| FAS threshold | 0.70 | `AntiSpoofingEngine.kt:110` | Điểm real | Không |
| FAS scale | 2.7 | `AntiSpoofingEngine.kt:108` | Crop RGB | Không |
| FAS input | 80x80 | `AntiSpoofingEngine.kt:107` | Tensor | Không |
| IR mean face | 18 | `IrOpticalAnalyzer.kt:21` | Tối thiểu mean luma | Không |
| IR contrast | 1.15 | `IrOpticalAnalyzer.kt:22` | Mặt/nền | Không |
| IR saturation | 0.20 | `IrOpticalAnalyzer.kt:23` | Tỷ lệ pixel >=250 | Không |
| IR stddev | 4.0 | `IrOpticalAnalyzer.kt:24` | Tính texture | Không |
| Parallax A/B | 0.15/-20 | `ParallaxMapper.kt:12` | Delta X | Có thể đổi runtime |
| Session timeout | 90,000ms | `KioskSessionManager.kt:4` | Phiên hoạt động | Không |
| Expiry warning | 15 giây | `KioskSessionManager.kt:6` | Cảnh báo hết phiên | Không |

## 11. Ghi log và dữ liệu thực nghiệm
- Logger benchmark ghi CSV khi người dùng bật recording: `getExternalFilesDir("benchmark")/liveness_benchmark.csv`, fallback `filesDir/liveness_benchmark.csv`: [LivenessBenchmarkLogger.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:250).
- Header gồm timestamp, datetime, session_id, ground_truth, attack_type, is_bona_fide, distance_cm, mode, tracking_id, decision, is_correct, real/print/screen scores, predicted class, IR/RGB pass, IR metrics, latency và rejection reason: [LivenessBenchmarkLogger.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:142).
- Có tính APCER/BPCER/ACER và breakdown theo attack scenario trong logger: [LivenessBenchmarkLogger.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:149).
- `recordSample` chỉ ghi khi `isRecording=true`; dữ liệu đang ghi có thể mất nếu process bị dừng vì chỉ append ngay và không có cơ chế backup/version: [LivenessBenchmarkLogger.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:267).
- Android Log tags quan trọng: `FaceNetModel`, `AntiSpoofingEngine`, `UserFaceRepository`, `FR_DIAGNOSTIC`, cùng nhiều log console custom bằng `appendLog`.
- APK không tự động xuất báo cáo; UI chỉ mở lại/logger export trong console.

Đối chiếu cột ISO/IEC 30107-3:
- Có: ground truth, attack type, is_bona_fide, distance_cm, decision, is_correct, APCER/BPCER/ACER tính toán.
- Thiếu: subject-level `SubjectId` độc lập với trackingId; APCER theo từng subject/trial; `PAI`/material chi tiết vượt enum nội bộ; camera/environment metadata; confidence threshold sweep; enrollment id; repeated trial; `PresentationId`; duplicate frame/grouping.
- `trackingId` của ML Kit không phải SubjectId sinh viên và có thể được reset khi khung hình biến đổi: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1312).

## 12. Vấn đề phát hiện

### Cao
- **Mật liveness engine không tải được model:** khi `antiSpoofingEngine` chưa sẵn sàng, code đặt `isLivenessVerified=true` và tiếp tục nhận diện, thay vì fail closed. Điều này làm mất lớp chống giả mạo nếu model thiếu/lỗi. Dẫn chứng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1449). Hướng xử lý: giữ trạng thái liveness fail và không gọi FaceNet cho tới khi model sẵn sàng.
- **Embedding lưu plaintext:** JSON embeddings nằm trong app-private files nhưng không mã hóa; Android backup có thể hỗ trợ backup theo cấu hình. Dẫn chứng: [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:101), [AndroidManifest.xml](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/AndroidManifest.xml:13). Hướng xử lý: mã hóa tại rest và hạn chế backup.
- **Ngưỡng FAS và nhận diện có thể được thao tác runtime:** mode liveness có nút chuyển RGB-only/IR-only trong UI kỹ thuật; đây là benchmark mode nhưng nếu quyền hoặc UI bị truy cập sai có thể làm giảm gate bảo mật. Dẫn chứng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:482). Hướng xử lý: khóa mode benchmark ra khỏi production/build release.
- **RGB/IR timestamp synchronization chưa được xử lý mạnh:** frame A và B dùng timestamp tương đối nhưng không có nguồn clock phần cứng chung; mapper chỉ là tham số hard-code. Dẫn chứng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1294), [ParallaxMapper.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/ParallaxMapper.kt:12). Hướng xử lý: đo độ trễ, calibrate per device, fail closed nếu lệch.

### Trung bình
- **Enrollment có thể kết thúc với ít hơn 3 mẫu:** timeout lưu embedding trung bình của số mẫu hiện có thay vì hủy nếu chưa đủ 3. Dẫn chứng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1658). Hướng xử lý: bắt buộc đủ 3 hoặc yêu cầu xác nhận.
- **DB một người dùng bỏ qua margin:** margin được gán `1.0` và không có top2, nên so khớp chỉ phụ thuộc threshold. Dẫn chứng: [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:154). Hướng xử lý: duy trì chính sách explicit cho closed-set/one-person DB.
- **Accidental reset liveness:** không face reset cả liveness và streak; trackingId mới reset đúng phần liveness nhưng dùng `resetVerificationStreak`; cần kiểm tra chuỗi state thực tế trên device. Dẫn chứng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1258), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1312).
- **TFLite chạy trên UI thread:** FaceNet/FAS và JPEG crop thực hiện trong ML Kit success listener; có thể jank và mất frame. Dẫn chứng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1254), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1389).
- **Fallback embedding private chưa nối:** không bịa là fallback đang thay model; method tồn tại nhưng không được gọi. Dẫn chứng: [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:84).

### Thấp
- **Thông tin PII trong log và UI:** logger có personLabel trong method CSV nhưng benchmark thực tế không truyền personLabel; Kiosk UI/log ghi tên, MSSV, ảnh hưởng quyền riêng. Dẫn chứng: [LivenessBenchmarkLogger.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:94), [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1839).
- **Ảnh chụp:** nút capture lưu ảnh `.jpg` có thể chứa PII; file chỉ ghi ở external storage khi user app có quyền phù hợp. Dẫn chứng: [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:2118).
- **Account data là sample in-memory:** không có persistence/RBAC server; tài khoản disabled được hard-code qua điều kiện sinh viên ID trong code. Dẫn chứng: [AccountRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/AccountRepository.kt:22).

## 13. Khoảng cách giữa kế hoạch và hiện trạng

| Hạng mục tham khảo | Trạng thái | Dẫn chứng |
|---|---|---|
| MobileFaceNet thật | Đã xong | [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:20) |
| Fall-back embedding không thay model | Đã xong: fallback private không được gọi | [FaceNetModel.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/FaceNetModel.kt:84) |
| MiniFASNet RGB thật | Đã xong | [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:126) |
| Liveness IR theo luật | Đã xong | [IrOpticalAnalyzer.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:20) |
| AND gate | Đã xong ở default; có thể đổi mode | [AntiSpoofingEngine.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:430) |
| TrackingId | Đã xong | [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1312) |
| Temporal voting liveness | Đã xong 3 frame | [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1384) |
| Cooldown | Đã xong | [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1428) |
| IDLE state | Đã xong | [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:68), `:711` |
| Log CSV | Đã xong, ghi khi bật | [LivenessBenchmarkLogger.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:250) |
| Mã hóa embedding | Chưa làm | [UserFaceRepository.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:101) |
| Đồng bộ RGB/IR phần cứng | Một phần: timestamp/mapper nhưng chưa calibration matrix | [KioskCameraFragment.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1294), [ParallaxMapper.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/util/ParallaxMapper.kt:12) |
| Navigation graph | Chưa làm; dùng Fragment transactions | [MainActivity.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/main/java/com/example/testcamera/MainActivity.kt:145) |

## 14. Hạn chế đã biết
- Không có số liệu APK/device thực nghiệm; mọi FPS, latency, APCER/BPCER hiện chỉ là `Chưa có số liệu` trừ giá trị test synthetic.
- Unit test sinh embedding mô phỏng và không chứng minh độ chính xác TFLite trên dữ liệu khuôn mặt thực: [FaceRecognitionPipelineTest.kt](/c:/Users/hoang/Desktop/New%20folder/Project3/app/src/test/java/com/example/testcamera/FaceRecognitionPipelineTest.kt:16).
- Không có validation model shape tự động ngoài kích thước embedding cố định.
- Không có kết nối backend; dữ liệu sinh viên/tài khoản mẫu không phải dữ liệu live.
- Không có đo liveness APCER/BPCER trong code với dataset thật; logger hỗ trợ ghi khi người dùng tự chọn ground truth.
- Không có thông tin camera real, sản xuất, firmware, frame format, gain/exposure và FOV thực nghiệm.

## 15. Danh sách câu hỏi cần xác nhận
- Thiết bị kiosk thực tế là model Android nào, phiên bản Android/API level và dung lượng RAM/CPU?
- Camera USB có hỗ trợ format/frame size khác ngoài 640x480 NV21 không?
- Hai camera có đồng bộ clock phần cứng hoặc chỉ so timestamp phần mềm?
- Tham số parallax hiện tại đã được calibrate trên kiosk thực hay mới là giả định `ZM-MTW172`?
- Model `mobilefacenet.tflite` có header/input/output schema xác nhận 112x112 và 192 embedding không?
- Model `silentface.tflite` được huấn luyện theo dataset nào và có output thực tế [print, real, screen] đúng thứ tự không?
- Ngưỡng FaceNet `0.70`/margin `0.08` đã qua đánh giá dữ liệu thực trên populace kiosk hay là ngưỡng thử nghiệm?
- Enrollment với ít hơn 3 mẫu sau timeout có được phép theo chính sách vận hành không?
- Có bắt buộc chế độ Hybrid AND trong release không; UI có thể chuyển mode cho người khác không?
- Biometric embedding và ảnh capture có yêu cầu mã hóa/retention/quyền riêng nào không?
- File benchmark nằm ở external app files được share/bảo vệ bằng Android sandbox nào; ai có quyền truy cập?
- Ground truth của logger được chọn thủ công; quy trình thu thập và subject consent có được tài liệu hóa không?

## Phụ lục

### A. Bảng file quan trọng

| File | Vai trò |
|---|---|
| `app/build.gradle.kts` | SDK, thư viện, asset noCompress |
| `app/src/main/AndroidManifest.xml` | Camera/USB, Activity launcher |
| `MainActivity.kt` | permission, receiver USB, session dialog, điều hướng |
| `KioskCameraFragment.kt` | điều phối toàn pipeline và trạng thái UI |
| `ml/FaceNetModel.kt` | model nhận diện |
| `ml/AntiSpoofingEngine.kt` | MiniFASNet + IR + gate |
| `util/IrOpticalAnalyzer.kt` | luật IR |
| `util/ParallaxMapper.kt` | ánh xạ RGB-IR |
| `util/NV21ToBitmapConverter.kt` | crop và JPEG bitmap |
| `data/UserFaceRepository.kt` | embedding JSON và cosine/margin |
| `data/AccountRepository.kt` | account/RBAC mẫu |
| `data/KioskSessionManager.kt` | timeout/phiên |
| `ml/LivenessBenchmarkLogger.kt` | CSV/APCER/BPCER |

### B. Sơ đồ bổ sung

#### Sequence diagram một lần nhận diện

```mermaid
sequenceDiagram
    participant CAMB as Camera RGB B
    participant CAMA as Camera IR A
    participant FRAG as KioskCameraFragment
    participant MLK as ML Kit
    participant FAS as AntiSpoofingEngine
    participant FN as FaceNetModel
    participant DB as UserFaceRepository
    participant UI as Student/Admin UI

    CAMB->>FRAG: NV21 frame
    CAMA-->>FRAG: NV21 frame mới nhất + timestamp
    FRAG->>MLK: InputImage NV21 640x480
    MLK-->>FRAG: faces + boundingBox + trackingId
    FRAG->>FRAG: Quality check size/pose/clip
    FRAG->>FAS: RGB NV21 + IR NV21 + mapped BBox + deltaT
    FAS-->>FRAG: isLive/IR pass/RGB pass/reason
    alt 3 khung liveness pass
        FRAG->>FN: Crop RGB 112x112
        FN-->>FRAG: embedding 192/L2-normalized
        FRAG->>DB: cosine + threshold + margin
        DB-->>FRAG: top1/match result
        alt 3 streak match
            FRAG->>UI: KioskSessionManager.startSession(account)
            UI-->>FRAG: điều hướng sau 1000ms
        else no match
            FRAG-->>FRAG: UNRECOGNIZED + auto reset
        end
    else liveness fail
        FRAG-->>FRAG: cooldown 2.5/5/15 giây
    end
```

#### Sơ đồ luồng dữ liệu

```mermaid
flowchart TD
    A["USB Camera A IR"] -->|"NV21 clone"| B["latestIrFrameBytes"]
    C["USB Camera B RGB"] -->|"NV21 frame"| D["ML Kit NV21"]
    D --> E["BoundingBox + trackingId"]
    E --> F["Quality gate"]
    F --> G["RGB 80x80 MiniFAS crop"]
    B --> H["IR luma metrics"]
    E --> I["Parallax RGB→IR box"]
    G --> J["MiniFASNet3 classes"]
    H --> K["IR pass rule"]
    I --> H
    J --> L["AND/OR mode gate"]
    K --> L
    L -->|"live"| M["RGB 112x112 crop"]
    M --> N["MobileFaceNet embedding 192"]
    N --> O["registered_faces.json"]
    O --> P["Cosine top1/top2"]
    P -->|"threshold 0.70 + margin 0.08"| Q["AccountRepository"]
    Q -->|"active"| R["KioskSessionManager"]
    R --> S["StudentProfile/AdminDashboard"]
```

### C. Hướng dẫn tái hiện

1. Mở project bằng Android Studio từ thư mục gốc.
2. Đảm bảo hai camera UVC có PID nhận diện IR/RGB hoặc xác nhận fallback assignment.
3. Cấp quyền camera và quyền USB.
4. Mô hình và asset trong `app/src/main/assets/` phải cùng APK; `noCompress += "tflite"` đã được cấu hình.
5. Build/test:
   - `.\gradlew.bat testDebugUnitTest`
   - Không có lệnh Android smoke-test được tài liệu hóa trong project.
6. Chạy app trên thiết bị; kiểm tra logcat tag:
   - `FaceNetModel`
   - `AntiSpoofingEngine`
   - `UserFaceRepository`
   - `FR_DIAGNOSTIC`
   - các dòng `[LIVENESS]`, `[FR]`, `[RBAC]` trong `appendLog`.
7. CSV benchmark xuất tại thư mục app external: `Android/data/<applicationId>/files/benchmark/liveness_benchmark.csv` khi `getExternalFilesDir("benchmark")` khả dụng.
8. Quy trình benchmark:
   - Chọn ground truth bằng UI attack scenario/distance.
   - Bật recording.
   - Thu đủ bona-fide và từng loại attack.
   - Dừng ghi và lấy CSV để tính/tổng hợp; logger tự tính APCER/BPCER/ACER trong phiên ghi.
9. Số liệu cần đo ngoài code: accuracy/FRR/FAR, APCER/BPCER/ACER theo dataset thật, FPS, inference latency, end-to-end latency, memory peak, thời gian mở camera, tỷ lệ timeout/error.

## Tóm tắt 10 dòng

1. Hệ thống là kiosk Android hai camera UVC, Camera B RGB và Camera A IR.
2. ML Kit phát hiện khuôn mặt, tracking và crop; không dùng CameraX nhưng dùng AndroidUSBCamera.
3. FaceNet thật `mobilefacenet.tflite` tạo embedding 192 chiều rồi L2 normalize.
4. So khớp cosine dùng top1 threshold 0.70 và margin 0.08 với DB hơn một người.
5. Liveness mặc định AND của IR rule và MiniFASNet3-class RGB, 3 frame liên tiếp.
6. Nhận diện thành công sau 3 streak nhưng thực tế không điều hướng nếu account thiếu hoặc disabled.
7. Embedding và danh bạ sinh viên hiện chủ yếu lưu plaintext/in-memory; chưa có backend hoặc mã hóa embedding.
8. Hệ thống có benchmark CSV/APCER/BPCER/ACER nhưng không có dữ liệu benchmark thật trong repo.
9. Rủi ro lớn nhất: engine liveness model fail đang bypass; mã hóa embedding chưa có; calibration/sync RGB-IR còn giả định.
10. Không thể báo cáo độ chính xác, latency hoặc APCER/BPCER thực tế mà không tiến hành đo trên thiết bị/dataset đã xác nhận.
