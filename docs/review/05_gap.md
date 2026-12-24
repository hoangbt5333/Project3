# 05 — Đối chiếu khoảng cách (Gap Analysis): Checklist, CSV, Dữ liệu, Bảo mật & Test

Ghi chú: Không tìm thấy file `baocao.txt` trong repository (đã kiểm tra toàn bộ cây thư mục); bảng đối chiếu dưới đây dựa trên checklist nguyên tắc thiết kế và yêu cầu đánh giá thực nghiệm trong `AGENTS.md` (cùng tổng hợp từ các bước [01_map.md](01_map.md)–[04_state_ui.md](04_state_ui.md)).

## 1. Đối chiếu checklist thiết kế và thực nghiệm

| Hạng mục checklist | Trạng thái | Dẫn chứng & giải thích |
|---|---|---|
| Dùng model thật `mobilefacenet.tflite` (192 chiều, L2-normalize nhất quán) | **Đã xong** | `FaceNetModel.kt:15-17`, `:27-31`, `:84`; `UserFaceRepository.kt:324-349` |
| Không dùng hàm fallback nhận diện thay model | **Code chết** | `FaceNetModel.extractFallbackEmbedding` (`FaceNetModel.kt:108-131`) là `private` và không có lời gọi nào trong `app/src` |
| Không lấy "người gần nhất", kiểm tra ngưỡng + margin + DB rỗng | **Một phần** | Đã có `threshold = 0.70f`, `minMargin = 0.08f`, single-user `0.78f` và check rỗng (`UserFaceRepository.kt:231`, `:261-302`); còn nghịch lý hạ ngưỡng từ `0.78f -> 0.70f` khi thêm người thứ 2 và chưa hiệu chuẩn ngưỡng trên ảnh thật |
| Không dùng chung buffer giữa embedding đăng ký và hiện tại | **Đã xong** | Cấp phát `ByteBuffer`/`FloatArray` mới mỗi lần trích xuất và tính trung bình (`FaceNetModel.kt:66`, `:69`, `:88`; `UserFaceRepository.kt:327`) |
| Ngưỡng tập trung một nơi, có ghi chú metric & chiều so sánh | **Một phần** | `DEFAULT_MATCH_THRESHOLD` (`0.70f`) và `DEFAULT_MIN_MARGIN` (`0.08f`) đặt tại `UserFaceRepository.kt:42-43`, nhưng `checkDuplicateFace` có default `0.72f` (`:169`) lệch với `DEFAULT_DUPLICATE_THRESHOLD = 0.75f` (`:44`) |
| Tiền xử lý chuẩn cho nhận diện (align landmark, xoay/lật, stride, format) | **Một phần** | Đã crop vuông 1:1 + padding 20% + resize `112×112` (`NV21ToBitmapConverter.kt:26-102`), nhưng tắt landmark (`LANDMARK_MODE_NONE`), không xoay/lật, giả định `rowStride == width` và bỏ qua `DataFormat` (`KioskCameraFragment.kt:342`, `:1220`, `:1257`) |
| Liveness cổng `AND` (IR + MiniFASNet RGB), MiniFASNet chỉ chạy trên RGB | **Một phần** | Mặc định `HYBRID_AND` (`AntiSpoofingEngine.kt:137`, `:395`, `:403`, `:430-453`); nhưng nút đổi mode `RGB_ONLY`/`IR_ONLY` trong Tech Mode không tự reset về `HYBRID_AND` khi quay lại chế độ SV (`KioskCameraFragment.kt:486-501`, `:586-597`) |
| Temporal voting N-1/N frame & cooldown tăng dần + UI trung tính | **Đã xong** | 3 frame liveness (`200ms`/lần) + 3 frame match (`KioskCameraFragment.kt:78-84`, `:1389-1436`); cooldown `2.5s -> 5s -> 15s` và thông báo UI trung tính (`:769-770`, `:1442-1447`) |
| Liveness & nhận diện cùng `trackingId`, cùng cặp frame, chống tráo mặt | **Một phần** | Reset khi `trackId != currentTrackingId` (`KioskCameraFragment.kt:1324-1332`), nhưng không kiểm tra `trackId == null`, chỉ check liveness 3 frame đầu rồi bỏ qua ở các frame match sau (`:1389`), và lấy `rgbTimestamp` *sau* ML Kit (`:1314-1318`) |
| Fail-closed khi lỗi (camera mất frame / model load lỗi / exception) | **Một phần** | Mất frame IR ở `HYBRID_AND` và lỗi inference là fail-closed (`AntiSpoofingEngine.kt:364-367`, `:394-400`); **nhưng `antiSpoofingEngine == null || !fas.isModelReady()` lại FAIL-OPEN** (`isLivenessVerified = true` tại `KioskCameraFragment.kt:1460`), và nhánh liveness/enrollment thiếu `try/catch` |
| Ánh xạ bbox RGB -> IR theo khoảng cách | **Một phần** | Có `ParallaxMapper` theo `faceW` (`ParallaxMapper.kt:16-61`), nhưng tham số hard-coded chưa calibrate và không scale theo tỷ lệ phân giải RGB/IR |
| Điều hướng chỉ khi xác thực thành công; reset toàn bộ state | **Một phần** | Điều hướng đúng điều kiện (`KioskCameraFragment.kt:1949-1978`); nhưng chưa reset `enrollmentSamples`, `LIVENESS_FAILED`, `UNRECOGNIZED`, `livenessCooldownUntilMs`, `tvRecognitionResultB` đầy đủ khi mất mặt/đổi người (`:1266-1281`, `:1324-1332`) |
| Xử lý ML/IO nặng ngoài Main thread | **Chưa làm** | Không dùng Coroutines/Executor; crop JPEG, 2 model TFLite và `FileWriter` CSV chạy đồng bộ trong `runOnUiThread` (`KioskCameraFragment.kt:1264-1513`) |
| Code chết / chưa nối khác trong codebase | **Code chết / Chưa nối** | `latestIrMetrics` (`KioskCameraFragment.kt:130`), `IrMetrics.toTelemetryString` (`IrOpticalAnalyzer.kt:17`), `NV21ToBitmapConverter.convertNv21ToBitmap` (`:12`), `UsbDiagnosticHelper.isKioskCamera` (`:49`), `autoRequestPermissionForUvcDevices` (`:82`), `UserFaceRepository.findUserByName` (`:164`), `resetDatabase` (`:212`), `AntiSpoofingEngine.classifyLiveness(Bitmap,...)` (`:488`) |
| Mã hóa embedding & ẩn danh log | **Chưa làm** | `registered_faces.json` lưu plaintext và `allowBackup="true"` (`UserFaceRepository.kt:100-125`; `AndroidManifest.xml:12`); log chứa tên và MSSV (`KioskCameraFragment.kt:1860`, `:1894`) |
| Benchmark CSV & so sánh 3 cấu hình (IR / RGB / Hybrid) | **Một phần** | Có `LivenessBenchmarkLogger` tính APCER/BPCER/ACER (`LivenessBenchmarkLogger.kt:158-232`), nhưng thiếu cột CSV và chưa có dữ liệu đo thật |

## 2. Đối chiếu cột CSV log (`LivenessBenchmarkLogger`)

`LivenessBenchmarkLogger.CSV_HEADER` hiện có **23 cột** (`app/src/main/java/com/example/testcamera/ml/LivenessBenchmarkLogger.kt:142`):
`timestamp`, `datetime`, `session_id`, `ground_truth`, `attack_type`, `is_bona_fide`, `distance_cm`, `mode`, `tracking_id`, `decision`, `is_correct`, `real_score`, `print_score`, `screen_score`, `pred_class`, `ir_pass`, `rgb_pass`, `ir_contrast`, `ir_mean_face`, `ir_mean_bg`, `ir_sat_ratio`, `latency_ms`, `rejection_reason`.
*(Lưu ý: `LivenessResult.CSV_HEADER` tại `AntiSpoofingEngine.kt:118` gồm 16 cột chỉ được test trong `AntiSpoofingEngineTest.kt:206`, không dùng để ghi file khi chạy app.)*

| Cột cần cho đánh giá ISO/IEC 30107-3 & 3 cấu hình offline | Tình trạng trong `LivenessBenchmarkLogger` | Dẫn chứng & thiếu sót cụ thể |
|---|---|---|
| `Timestamp` | **Đã có** | `timestamp`, `datetime` (`LivenessBenchmarkLogger.kt:142`) |
| `SubjectId` (ẩn danh) | **Còn thiếu** | Chỉ có `tracking_id` của ML Kit (thay đổi mỗi lần mất/lệch mặt), không có ID đối tượng ẩn danh để chia tập theo người |
| `TrackingId` | **Đã có** | `tracking_id` (`LivenessBenchmarkLogger.kt:142`) |
| `IsAttack` | **Có gián tiếp** | `is_bona_fide` (giá trị ngược lại: `IsAttack = !is_bona_fide`, `:105`, `:142`) |
| `AttackType` | **Đã có** | `ground_truth` / `attack_type` (`AttackScenario`, `:14-22`, `:103-104`) |
| `Distance` | **Đã có** | `distance_cm` (`40`, `60`, `80`, `:33-37`, `:106`) |
| `Lighting` | **Còn thiếu** | Không ghi điều kiện chiếu sáng môi trường |
| Điểm lớp IR (`IRMean`, `IRStd`, `IRContrast`, `IRSatRatio`) | **Thiếu `IRStd` (và `DeltaTimestampMs`)** | Có `ir_mean_face`, `ir_mean_bg`, `ir_contrast`, `ir_sat_ratio`, `ir_pass`; **thiếu `stdDevFace`** dù `IrOpticalAnalyzer` có dùng `stdDevFace < 4.0f` (`IrOpticalAnalyzer.kt:9`, `:145`) -> không thể tái hiện/quét ngưỡng luật IR offline chính xác |
| Điểm lớp MiniFASNet (`RealScore`, `PrintScore`, `ScreenScore`) | **Đã có** | `real_score`, `print_score`, `screen_score`, `pred_class`, `rgb_pass` (`LivenessBenchmarkLogger.kt:112-116`) |
| `FaceNetDistance` (hoặc similarity / margin) | **Còn thiếu** | Logger chỉ ghi ở bước liveness (`KioskCameraFragment.kt:1416`); thiếu điểm cosine/khoảng cách FaceNet để biết mẫu tấn công có phải ảnh/video của chính người đã đăng ký hay không |
| `FinalResult` (sau voting + FaceNet) | **Một phần** | Chỉ có `decision` (kết quả liveness 1 frame), chưa có quyết định cuối sau temporal voting 3 frame và FaceNet |
| `LatencyMs` | **Một phần** | Có `latency_ms` của `classifyLiveness` (`AntiSpoofingEngine.kt:468`), thiếu latency của ML Kit và FaceNet |
| `PresentationId` / `TrialId` | **Còn thiếu** | Không có mã phiên thử nghiệm để gộp nhiều frame thuộc cùng 1 lượt trình diễn (presentation) theo chuẩn ISO/IEC 30107-3 |

## 3. Số liệu thực nghiệm trong repository

- **Chưa có.**
- Kết quả quét toàn bộ repo (ngoại trừ thư mục build/IDE): không tồn tại file `.csv` benchmark, không có file `.log` thu từ thiết bị, không có bộ ảnh khuôn mặt thật hay tấn công (chỉ có icon `ic_launcher*.webp` và drawable XML).
- Mọi giá trị trong `FaceRecognitionPipelineTest.kt` và `LivenessBenchmarkLoggerTest.kt` đều là dữ liệu giả lập trong test JVM.

## 4. Lưu trữ dữ liệu sinh trắc học và riêng tư

| Hạng mục | Thực tế trong code | Rủi ro | Dẫn chứng |
|---|---|---|---|
| Mã hóa embedding khi lưu | **Không mã hóa** | `registered_faces.json` lưu plaintext mảng 192 float trong `context.filesDir`; thêm nữa `AndroidManifest.xml` bật `android:allowBackup="true"` trong khi `backup_rules.xml` và `data_extraction_rules.xml` đang là file mẫu rỗng (commented out), nên dữ liệu không bị loại trừ khỏi backup | `app/src/main/java/com/example/testcamera/data/UserFaceRepository.kt:46`, `:100-125`; `app/src/main/AndroidManifest.xml:12-14`; `app/src/main/res/xml/backup_rules.xml:8-13`; `app/src/main/res/xml/data_extraction_rules.xml:6-18` |
| Lưu ảnh khuôn mặt | **Không lưu trong luồng tự động; có nút chụp thủ công** | Luồng đăng ký/xác thực `recycle()` bitmap crop ngay sau inference; tuy nhiên chế độ kỹ thuật có `captureImageA()`/`captureImageB()` lưu ảnh `.jpg` ra `getExternalFilesDir(DIRECTORY_PICTURES)` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1476`, `:1843`, `:2141-2209` |
| Log lộ thông tin cá nhân (PII) | **Có lộ PII** | `appendLog` ghi tên đầy đủ và MSSV (`displayName`, `accountId`) lên console; `Log.d("FR_DIAGNOSTIC", ...)` ghi `studentId` ra Logcat | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1480`, `:1767`, `:1860-1863`, `:1894`, `:1964` |
| Xác thực Admin | **Hash SHA-256 + salt khi đổi PIN** | Sau khi đổi PIN lưu hash SHA-256 + salt trong `SharedPreferences`, nhưng trước khi đổi lần đầu chấp nhận PIN mặc định hard-code trong mã nguồn | `app/src/main/java/com/example/testcamera/data/AdminPinManager.kt:29`, `:42-48`, `:72-79` |

## 5. Kiểm thử tự động (Unit test & Instrumented test)

| Nhóm test | File test hiện có | Phạm vi đã kiểm tra | Khoảng trống còn thiếu |
|---|---|---|---|
| So khớp embedding & từ chối người lạ | `app/src/test/java/com/example/testcamera/FaceRecognitionPipelineTest.kt` | Cosine similarity (`:34`), DB rỗng trả `null` (`:120`), margin `< 0.08f` bị từ chối (`:143`), hồi quy 1 người dùng từ chối vector `0.73f` (`:216-253`), kiểm tra vector 0/NaN (`:128`), trung bình L2-norm (`:183`) | Toàn bộ vector là **giả lập bằng `Random`** (không chạy `mobilefacenet.tflite` thật); `testUnregisteredPersonIsStrictlyRejected` (`:80-92`) không gọi `findBestMatch`; chưa có test cho kịch bản **DB 2 người làm ngưỡng hiệu lực hạ từ `0.78f -> 0.70f`** khiến vector `0.73f` lọt qua |
| Liveness & benchmark | `AntiSpoofingEngineTest.kt`, `LivenessBenchmarkLoggerTest.kt` | `calculateExpandedBox` với 7 case biên ảnh (`AntiSpoofingEngineTest.kt:16-168`), `FasClass`, format CSV và công thức `computeStats` (`LivenessBenchmarkLoggerTest.kt:41-106`) | Không test `silentface.tflite`, không test `IrOpticalAnalyzer.analyze`, không test `ParallaxMapper.mapRgbToIr`, không test cổng `HYBRID_AND` vs `RGB_ONLY`/`IR_ONLY` khi thiếu IR hoặc `delta > 350ms` |
| State machine, RBAC & logic kiosk | `KioskLogicTest.kt`, `GradeRepositoryTest.kt` | Số lượng enum `VerificationState`/`CameraUiMode`, `KioskSessionManager`, `KioskLockManager`, `AdminPinManager`, `GradeRepository` | Không test `KioskCameraFragment` state transitions, không test reset state/streak khi đổi `trackingId` hoặc mất mặt, không test `NV21ToBitmapConverter` |
| Instrumented test trên Android | `ExampleInstrumentedTest.kt` | Chỉ có boilerplate `useAppContext()` (`:18-23`) | Chưa có test end-to-end hoặc TFLite/ML Kit trên thiết bị thật/emulator |
