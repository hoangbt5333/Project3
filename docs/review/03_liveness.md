# 03 — Rà soát liveness và đồng bộ 2 camera

Tham chiếu từ [01_map.md](01_map.md): cổng liveness chạy trước FaceNet trong `KioskCameraFragment.processFaceDetectionFrame` (`app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1389-1466`). Toàn bộ nhận định dưới đây chỉ dựa trên đọc tĩnh mã nguồn; **chưa có số liệu thực nghiệm** (APCER, BPCER, ACER, độ trễ IR-RGB trên thiết bị thật).

## 1. Các lớp liveness thực sự được gọi và cổng quyết định

| Thành phần | Đường gọi thực tế | Vai trò / Cổng quyết định | Dẫn chứng |
|---|---|---|---|
| `AntiSpoofingEngine.classifyLiveness(rgbNv21, ...)` | Gọi từ `KioskCameraFragment` khi `fas != null && fas.isModelReady()` | Điều phối 2 nhánh kiểm tra và áp dụng cổng quyết định theo `mode` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1396-1408`; `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:377-483` |
| Nhánh 1: Luật vật lý IR (`IrOpticalAnalyzer.analyze`) | Gọi trong `classifyLiveness` nếu có `irNv21`, `irFaceBox`, kích thước > 0 và `deltaTimestampMs <= 350L` | Tính thống kê kênh Y vùng mặt + nền xung quanh -> `irPass` | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:394-400`; `app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:45-165` |
| Nhánh 2: `MiniFASNetV2` (`silentface.tflite`) | Gọi trong `classifyLiveness` qua `extractFasCropFromNv21` + `runRgbFas` | Phân loại 3 lớp (`PRINT_2D`, `REAL_FACE`, `SCREEN_OR_3D`) trên crop RGB -> `rgbFasPass` | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:403-425` |
| Cổng quyết định mặc định (`HYBRID_AND`) | `mode = LivenessMode.HYBRID_AND` | **Cổng AND**: yêu cầu `irMetrics != null && irPass && rgbFasPass` | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:137`, `:430-453` |
| Cổng phụ trong chế độ kỹ thuật (`RGB_ONLY`, `IR_ONLY`) | Chuyển đổi qua nút `btnToggleLivenessMode` trong `TECH_DIAGNOSTICS` | Chỉ xét nhánh tương ứng; **lỗi:** nếu chuyển sang `RGB_ONLY`/`IR_ONLY` rồi nhấn `btnToggleTechMode` về chế độ SV trong cùng Fragment thì `engine.mode` không reset về `HYBRID_AND` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:486-501`, `:586-597`; `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:454-466` |
| Temporal voting | Trong `KioskCameraFragment` | Yêu cầu `REQUIRED_LIVENESS_FRAMES = 3` frame liên tiếp `isLive == true`, cách nhau `>= 200ms` (`LIVENESS_SAMPLE_INTERVAL_MS`) | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:83-84`, `:1389-1436` |
| Overload chưa nối (`classifyLiveness(Bitmap, ...)`) | Không có lời gọi trong `app/src` | Chỉ tồn tại ở `AntiSpoofingEngine.kt:488`; luồng app gọi overload `ByteArray` | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:488-587` |

## 2. Lớp IR (`IrOpticalAnalyzer`): đặc trưng, ngưỡng, `rowStride` và YUV

| Hạng mục | Thực tế trong mã nguồn | Dẫn chứng | Đánh giá / Vấn đề |
|---|---|---|---|
| Đặc trưng trích xuất | Kênh Y (`0..255`) trong `irBox`: `meanFace`, `stdDevFace`, `satRatio` (tỷ lệ pixel `>= 250`), `maxPixel`; và vùng nền `bgMargin = 24px` (trái, trên, phải ngoài `irBox`) -> `meanBg`, `contrast = meanFace / max(1f, meanBg)` | `app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:68-126` | Vùng nền thiếu phía dưới; 3 dải `bgSamples` không đối xứng (`boxRight` thay vì `boxRight + 24` ở dải trên `:107`); nếu `bgPixelCount == 0` fallback `meanBg = 30.0f` (`:125`) |
| Ngưỡng lọc | `MIN_FACE_MEAN = 18.0f`, `MIN_CONTRAST_RATIO = 1.15f`, `MAX_SATURATION_RATIO = 0.20f`, `MIN_STD_DEV = 4.0f`, kích thước `boxW >= 10 && boxH >= 10` | `app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:36-39`, `:63`, `:132-153` | Ngưỡng cố định (hard-coded), chưa có hiệu chuẩn theo môi trường/khoảng cách |
| Xử lý `rowStride` | Hàm `analyze` có tham số `rowStride: Int = width` (`:50`), nhưng `AntiSpoofingEngine` gọi `IrOpticalAnalyzer.analyze(irNv21, irWidth, irHeight, irFaceBox)` **không truyền `rowStride`** | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:395`; `app/src/main/java/com/example/testcamera/util/IrOpticalAnalyzer.kt:50`, `:78`, `:114` | Luôn giả định `rowStride == irWidth` (packed) |
| Định dạng YUV từ Camera A | `onPreviewData(data, format)` của Camera A bỏ qua tham số `format`, sao chép thẳng `data.clone()`; chưa kiểm tra `data.size >= irWidth * irHeight` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1139-1147` | **Cần xác nhận:** thiết bị UVC IR trả đúng NV21/YUYV/YUV có byte đầu là Y hay định dạng khác (ví dụ RGBA/MJPEG) |

## 3. Lớp `MiniFASNetV2` (`silentface.tflite`): input, crop, kênh, chuẩn hóa

| Hạng mục | Thực tế trong mã nguồn | Dẫn chứng |
|---|---|---|
| Camera đầu vào | **Camera B (RGB)** qua `rgbNv21` (không dùng ảnh IR cho model này) | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1399`; `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:378`, `:403` |
| Crop & Scale | `calculateExpandedBox` mở rộng bbox theo `SCALE_FACTOR = 2.7f`, dịch tâm nếu chạm biên ảnh (giữ hình vuông nếu đủ chỗ); căn tọa độ chẵn NV21; nén `YuvImage.compressToJpeg(..., 95)` -> `BitmapFactory` -> resize `80×80` (`INPUT_SIZE = 80`) | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:140-201`, `:244-283` |
| Layout tensor & thứ tự kênh | `ByteBuffer` float32 `NCHW [1, 3, 80, 80]`; thứ tự kênh **B, G, R** (ghi hết kênh Blue, rồi Green, rồi Red) | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:322-350` |
| Chuẩn hóa pixel | Giữ nguyên dải float `[0.0, 255.0]` (**không chia 255**, không trừ mean) | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:319-320`, `:334-347` |
| Index lớp "real" & ngưỡng | Output 3 phần tử: `0 = PRINT_2D`, **`1 = REAL_FACE`**, `2 = SCREEN_OR_3D`. Đạt khi `predictedClass == FasClass.REAL_FACE` **VÀ** `realScore >= 0.70f` (`DEFAULT_THRESHOLD`) | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:39-47`, `:142`, `:412-425` |
| Rủi ro tiềm ẩn | Nén JPEG lossy quality 95 trước khi trích texture liveness; giả định `rowStride == width` và format NV21; chưa kiểm chứng runtime xem `silentface.tflite` xuất xác suất softmax hay logits thô | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:268-271`; `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1220` |

## 4. Ánh xạ bbox RGB sang IR và đồng bộ timestamp 2 camera

| Hạng mục | Thực tế trong mã nguồn | Dẫn chứng | Vấn đề |
|---|---|---|---|
| Ánh xạ theo khoảng cách | `ParallaxMapper.mapRgbToIr`: `computedDeltaX = (paramA * faceW + paramB).toInt()` với `paramA = 0.15f`, `paramB = -20.0f`, `deltaY = 0`, `scale = 1.0f` | `app/src/main/java/com/example/testcamera/util/ParallaxMapper.kt:16-19`, `:25-61`; `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1319` | Tham số cố định cho cụm ZM-MTW172; **không scale theo tỷ lệ `irWidth/rgbWidth` và `irHeight/rgbHeight`** (`rgbHeight` truyền vào không hề được dùng) |
| Xử lý lật / xoay | Có cờ `isMirrored: Boolean = false`; nếu `true` tính `(rgbWidth - rgbCenterX) + computedDeltaX`. Không có phép xoay | `app/src/main/java/com/example/testcamera/util/ParallaxMapper.kt:20`, `:42-46` | Chưa thấy nơi nào hiệu chuẩn/bật `isMirrored` theo phần cứng thực tế; nếu cảm biến IR ngược chiều RGB thì `irBox` lệch hoàn toàn khỏi mặt |
| Ghép frame theo timestamp | Camera A ghi `latestIrTimestamp = SystemClock.elapsedRealtime()` trong callback IR; Camera B **không** ghi timestamp khi nhận frame RGB mà lấy `rgbTimestamp = SystemClock.elapsedRealtime()` **sau khi ML Kit trả kết quả**; ngưỡng lệch tối đa `deltaTimestampMs <= 350L` | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1143-1144`, `:1220-1225`, `:1314-1318`; `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:394` | 1) Sai lệch thời điểm đo (so timestamp *sau ML Kit* với frame IR mới nhất, không phải thời điểm chụp RGB). 2) Ngưỡng `350ms` khá rộng. 3) `latestIrFrameBytes` và `latestIrTimestamp` là 2 biến `@Volatile` tách rời nên có thể đọc chéo frame khi callback IR cập nhật song song |

## 5. Khớp `trackingId`, đồng bộ frame và kịch bản tráo mặt

| Câu hỏi | Thực tế trong mã nguồn | Dẫn chứng |
|---|---|---|
| Liveness và nhận diện có cùng `trackingId`? | **Có cơ chế reset khi `trackId != currentTrackingId`**, nhưng không xử lý trường hợp `trackId == null` (`null == null` không reset) | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1324-1332` |
| Có chạy trên cùng frame không? | Chỉ frame pass liveness **thứ 3** chạy cả `classifyLiveness` và `performFaceVerification` trên cùng `frameBytes` RGB (`:1430-1436`, `:1508`). 2 frame match sau đó **bỏ qua hoàn toàn bước liveness** (`if (!isLivenessVerified)` ở `:1389`). Khi `UNRECOGNIZED` (`:1987-1993`), `resetLivenessStreak()` cũng **không** được gọi ngay | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1389`, `:1430-1436`, `:1508`, `:1897`, `:1987-1993` |
| **Kịch bản tráo mặt giữa chừng** | **Tồn tại lỗ hổng:** 1) Kẻ tấn công đưa mặt thật (hoặc ảnh khó phân biệt) qua 3 frame liveness đầu để bật `isLivenessVerified = true`, rồi ngay lập tức đưa ảnh/màn hình của nạn nhân vào cùng vị trí (ML Kit giữ nguyên `trackingId`) -> hệ thống bỏ qua `AntiSpoofingEngine`, chỉ chạy `FaceNet` 3 frame tiếp theo và chấp nhận nạn nhân. 2) Nếu `engine.mode` bị để ở `RGB_ONLY` hoặc `IR_ONLY` trong Tech Mode rồi chuyển sang SV (`btnToggleTechMode`), chỉ kiểm tra 1 phương thức | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1389-1436`, `:1507-1508`, `:486-492`, `:586-597` |

## 6. Xử lý khi camera IR mất frame hoặc model lỗi (Fail-closed vs Fail-open)

| Tình huống lỗi | Hành vi thực tế | Phân loại | Dẫn chứng |
|---|---|---|---|
| Camera IR mất frame / chưa kết nối / `delta > 350ms` (khi `AntiSpoofingEngine` sẵn sàng và đang ở `HYBRID_AND`) | `irMetrics = null`, `irPass = false`, `isLive = false` -> từ chối | **Fail-closed** | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:394-400`, `:431-438` |
| Lỗi `runRgbFas` khi inference exception | Trả `FloatArray(3)` toàn `0f` -> `realScore = 0 < 0.70f` -> `rgbFasPass = false` -> từ chối | **Fail-closed** | `app/src/main/java/com/example/testcamera/ml/AntiSpoofingEngine.kt:364-367`, `:424`, `:442` |
| **`antiSpoofingEngine == null` hoặc `!fas.isModelReady()`** (ví dụ thiếu/lỗi nạp `silentface.tflite`) | Nhánh `else` đặt thẳng **`isLivenessVerified = true`** và cho chạy tiếp nhận diện/đăng ký | **FAIL-OPEN (lỗi nghiêm trọng)** | `app/src/main/java/com/example/testcamera/KioskCameraFragment.kt:1396-1398`, `:1458-1461`, `:1507-1508` |

## 7. Đánh giá khả năng chống tấn công (suy luận thuần túy từ code)

| Kịch bản tấn công | Đánh giá dựa trên mã nguồn | Giới hạn / điều kiện chưa kiểm chứng |
|---|---|---|
| **Màn hình điện thoại / tablet** | Trong `HYBRID_AND`, có cơ sở chống tốt hơn cả ảnh in: `IrOpticalAnalyzer` bắt vùng màn hình tối/lóa trên kênh Y IR (`meanFace < 18`, `contrast < 1.15`, `satRatio > 0.20`), kết hợp `MiniFASNetV2` (crop 2.7× tìm viền thiết bị & moiré, lớp `SCREEN_OR_3D`) | Phụ thuộc đèn LED IR bật đúng, `ParallaxMapper` ánh xạ trúng mặt trên camera IR, `silentface.tflite` load thành công (nếu lỗi bị fail-open) và không bị tráo mặt sau 3 frame liveness đầu |
| **Ảnh in (giấy A4 / ảnh rửa)** | **Không thể khẳng định chống được chỉ từ code.** Luật IR chỉ đo `mean/stdDev/contrast/satRatio` — giấy phản xạ IR khá tốt nên ảnh in rõ nét dưới đèn LED IR có thể vượt cả 4 ngưỡng `IrOpticalAnalyzer`. Gánh nặng chặn ảnh in dồn vào `MiniFASNetV2` (`PRINT_2D`, crop 2.7×), nhưng lại bị giảm chi tiết tần số cao do nén JPEG 95% (`AntiSpoofingEngine.kt:270`) | Chưa có số đo APCER/BPCER thực tế theo từng loại giấy (`PRINT_LASER_COLOR`, `PRINT_INKJET_COLOR`, `GLOSSY_PHOTO`) |
| **Ảnh / video của chính người đã đăng ký** | Chỉ với tấn công đúng người đã đăng ký mới cô lập đo được liveness (do `FaceNet` sẽ cho điểm cosine cao). Với **video điện thoại của chính chủ**, `HYBRID_AND` có hai lớp cản (IR + `MiniFASNetV2`); với **ảnh in của chính chủ**, khả năng chặn phụ thuộc chủ yếu vào `MiniFASNetV2` và dễ tổn thương nếu `isLivenessVerified` chỉ kiểm tra 3 frame đầu rồi giữ nguyên theo `trackingId` | **Chưa có số liệu APCER/BPCER** trên ảnh/video của chính người đã đăng ký; cần thu thập qua `LivenessBenchmarkLogger` và phân tích offline 3 cấu hình `IR_ONLY`, `RGB_ONLY`, `HYBRID_AND` |
