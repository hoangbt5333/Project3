# 04 — Rà soát trạng thái, điều hướng UI, race condition và xử lý lỗi

Tham chiếu từ [01_map.md](01_map.md): toàn bộ state machine xác thực, UI overlay và điều hướng sau xác thực nằm trong `KioskCameraFragment` (`app/src/main/java/com/example/testcamera/KioskCameraFragment.kt`), `MainActivity` (`MainActivity.kt`) và `KioskSessionManager` (`data/KioskSessionManager.kt`).

## 1. State machine thật trong code (`VerificationState`) và cooldown

Code định nghĩa **9 trạng thái** trong `enum class VerificationState` (`KioskCameraFragment.kt:103-113`), **có** `IDLE`, `CHECKING_LIVENESS`, `LIVENESS_FAILED` và cơ chế cooldown tăng dần.

```mermaid
stateDiagram-v2
    [*] --> CAMERA_CONNECTING: onViewCreated (:324)
    CAMERA_CONNECTING --> IDLE: Camera B OPENED (:1188)
    IDLE --> CAMERA_CONNECTING: Camera B CLOSED/ERROR/detached (:973, :1199, :1211)
    IDLE --> CHECKING_LIVENESS: Có mặt đạt chuẩn & !isLivenessVerified (:1392)
    IDLE --> DETECTING: isLivenessVerified & chưa match (:1504)

    CHECKING_LIVENESS --> DETECTING: !isQualityOk (:1351) hoặc Liveness đủ 3 frame (:1430 -> :1504)
    CHECKING_LIVENESS --> IDLE: faces.isEmpty() (:1280)
    CHECKING_LIVENESS --> LIVENESS_FAILED: Liveness fail / trong cooldown (:1378, :1450)

    LIVENESS_FAILED --> CHECKING_LIVENESS: Có mặt đạt chuẩn & hết cooldown (:1376 -> :1392)
    LIVENESS_FAILED --> IDLE: Chỉ khi bấm btnRetryVerification (:478)

    DETECTING --> IDLE: faces.isEmpty() (:1280)
    DETECTING --> VERIFYING: performFaceVerification (:1840)

    VERIFYING --> VERIFYING: Match streak 1..2/3 (:1889)
    VERIFYING --> DETECTING: !isQualityOk (:1351) hoặc fail ở Tech mode (:1854, :1907, :1992)
    VERIFYING --> IDLE: faces.isEmpty() (:1280)
    VERIFYING --> SUCCESS: Đủ 3 match & account ACTIVE (:1949)
    VERIFYING --> ACCOUNT_DISABLED: Đủ 3 match & account DISABLED (:1923)
    VERIFYING --> UNRECOGNIZED: Embedding lỗi / no account / no match ở SV mode (:1854, :1907, :1992)

    UNRECOGNIZED --> IDLE: Tự reset sau 4500ms (:239, :824) hoặc bấm Retry (:478)
    ACCOUNT_DISABLED --> IDLE: Bấm xác nhận dialog (:2082) hoặc Retry (:478)
    SUCCESS --> [*]: Sau 1000ms chuyển Profile/Admin (:1967-1978)
```

| Trạng thái | Điều kiện vào (file:dòng) | Điều kiện ra (file:dòng) | Nơi reset / lưu ý |
|---|---|---|---|
| `CAMERA_CONNECTING` | Khởi tạo (`:324`), mất/chưa cấp quyền USB Cam B (`:973`, `:982`), Cam B `CLOSED`/`ERROR` (`:1199`, `:1211`) | Cam B `OPENED` (`:1188`) | Chưa reset liveness/verification streak khi vào `CAMERA_CONNECTING` |
| `IDLE` | Cam B `OPENED` (`:1188`), `faces.isEmpty()` từ `DETECTING`/`CHECKING_LIVENESS`/`VERIFYING` (`:1277-1280`), `btnRetryVerification` (`:478`), `toggleTechMode` (`:594`), auto-reset `UNRECOGNIZED` (`:239`), đóng dialog disabled (`:2082`) | Phát hiện mặt đạt chuẩn (`:1392`, `:1504`) hoặc mất Cam B | `setVerificationState(IDLE)` chỉ đổi UI, không tự gọi `resetVerificationStreak`/`resetLivenessStreak` |
| `DETECTING` | Đã pass liveness (`:1503-1505`), rớt quality từ `CHECKING_LIVENESS`/`VERIFYING` (`:1349-1352`), fail match ở `TECH_DIAGNOSTICS` (`:1854`, `:1907`, `:1992`) | `faces.isEmpty()` -> `IDLE`, hoặc vào `performFaceVerification` -> `VERIFYING` | Khi `!isQualityOk` đã reset streak ở `:1347-1348` |
| `CHECKING_LIVENESS` | Mặt đạt chuẩn, hết cooldown và `!isLivenessVerified` (`:1389-1392`) | Đủ 3 frame liveness (`:1430`) -> `DETECTING`/`VERIFYING`; 1 frame fail -> `LIVENESS_FAILED` (`:1450`); `!isQualityOk` (`:1351`); `faces.isEmpty()` (`:1280`) | `progressVerification` cập nhật `0..3`; nếu `fas == null || !fas.isModelReady()` bỏ qua trạng thái này (fail-open ở `:1460`) |
| `LIVENESS_FAILED` | Liveness fail (`:1450`) hoặc đang trong `now < livenessCooldownUntilMs` (`:1376-1378`) | Hết cooldown và có mặt đạt chuẩn quay lại -> `CHECKING_LIVENESS`; hoặc bấm `btnRetryVerification` (`:478`) | Cooldown tăng dần: lần 1 = `2.5s`, lần 2 = `5s`, lần `>= 3` = `15s` (`:1442-1447`). **Lưu ý:** `faces.isEmpty()` (`:1277`) không đưa `LIVENESS_FAILED` về `IDLE` |
| `VERIFYING` | Bắt đầu `performFaceVerification` (`:1840`), streak 1..2/3 (`:1889`) | Đủ 3 match -> `SUCCESS`/`ACCOUNT_DISABLED`; fail -> `UNRECOGNIZED`/`DETECTING`; mất mặt -> `IDLE`; `!isQualityOk` -> `DETECTING` | Timeout giữa 2 frame match liên tiếp `STREAK_TIMEOUT_MS = 1200ms` (`:79`, `:1869`) |
| `SUCCESS` | Đủ 3 match liên tiếp cùng ID và `account.isActive()` (`:1949`) | Ở `STUDENT_VERIFICATION`: sau `1000ms` điều hướng (`:1967-1978`); ở `TECH_DIAGNOSTICS`: giữ nguyên (`:1951-1956`) | Hủy `cameraIdleTimeoutRunnable` (`:787`); reset liveness & streak (`:1896-1897`) |
| `UNRECOGNIZED` | Ở chế độ SV khi embedding lỗi (`:1854`), thiếu account (`:1907`), no match (`:1992`) hoặc exception (`:1997`) | Tự về `IDLE` sau `4500ms` (`:86`, `:824`) hoặc bấm `btnRetryVerification` (`:478`) | Trong `4500ms` này, `faces.isEmpty()` không reset về `IDLE` và chặn nhận diện tiếp (`:1507`) |
| `ACCOUNT_DISABLED` | Đủ 3 match nhưng `!account.isActive()` (`:1912-1923`) | Bấm xác nhận trên `dialog_account_disabled` (`:2074-2082`) hoặc Retry (`:478`) | Dialog `setCancelable(false)` (`:2069`); sau khi đóng có cooldown `4000ms` (`:2078`) |

## 2. Điều hướng sang trang cá nhân / bảng điểm và chống điều hướng lặp

- **Điều kiện kích hoạt điều hướng:** **Không** điều hướng khi mới thấy mặt. Điều hướng sang `StudentProfileFragment` (rồi từ đó người dùng mới bấm sang `StudentTranscriptFragment` tại `StudentProfileFragment.kt:46`) hoặc `AdminDashboardFragment` chỉ kích hoạt sau khi đạt đủ: mặt đạt chất lượng (`:1344`) -> `isLivenessVerified = true` (`:1431`) -> 3 frame liên tiếp `findBestMatch` cùng `studentId` (`:1885-1896`) -> `account.isActive()` (`:1912`) -> `currentUiMode != TECH_DIAGNOSTICS` (`:1951`) -> `KioskSessionManager.startSession(account)` + `mainHandler.postDelayed(..., 1000)` (`KioskCameraFragment.kt:1963-1978`).
- **Chống điều hướng lặp:** Dùng cờ `isNavigatingToProfile = true` và `isAutoVerificationEnabled = false` (`:1959-1960`), chặn ở đầu `processFaceDetectionFrame` (`:1239`) và `performFaceVerification` (`:1808`).
- **Rủi ro điều hướng còn sót:** Lambda `mainHandler.postDelayed(..., 1000)` tại `:1967` là **ẩn danh, không được lưu tham chiếu để `removeCallbacks` trong `onDestroyView()`** (`:2294-2300`), và nếu trong 1 giây chờ chuyển trang mà người dùng có quyền bấm `btnToggleTechMode` (`toggleTechMode` gán lại `isNavigatingToProfile = false` ở `:589`), callback 1 giây sau vẫn chạy (`_binding != null && isAdded`) và điều hướng bất ngờ sang `AdminDashboardFragment`.

## 3. Reset state và rò rỉ dữ liệu người trước sang người sau

| Sự kiện | Những gì được reset | Những gì **KHÔNG** được reset & rủi ro | Dẫn chứng |
|---|---|---|---|
| Mất mặt (`faces.isEmpty()`) | `latestDetectedBox`, `latestNv21Bytes`, `latestIrMetrics`, `resetVerificationStreak()`, `resetLivenessStreak()`, xóa `faceOverlayA/B` | `enrollmentSamples` không clear; trạng thái `UNRECOGNIZED` và `LIVENESS_FAILED` không chuyển về `IDLE` (`:1277-1279`); `tvRecognitionResultB` vẫn giữ chữ kết quả của người trước | `KioskCameraFragment.kt:1266-1281` |
| Đổi `trackingId` | `currentTrackingId`, `isLivenessVerified`, `livenessPassStreak`, `resetVerificationStreak()` | `enrollmentSamples` không clear (trộn mẫu 2 người); nếu `trackId == null` thì `null != null` là `false` nên không reset; `livenessCooldownUntilMs` không reset (người sau chịu phạt cooldown của người trước); nếu đang `UNRECOGNIZED` vẫn bị chặn verify tới hết 4.5s (`:1507`) | `KioskCameraFragment.kt:1324-1332`, `:1376`, `:1507` |
| Về `IDLE` (`setVerificationState(IDLE)`) | Chỉ reset giao diện card trạng thái và màu overlay B | Không tự reset streak, `isLivenessVerified`, `enrollmentSamples`, cooldown hay `tvRecognitionResultB` | `KioskCameraFragment.kt:735-744`, `:1188` |
| Kết thúc phiên / chuyển sang người sau | `KioskSessionManager.endSession()` xóa `currentAccount = null` (`KioskSessionManager.kt:97`); `StudentProfileFragment`/`StudentTranscriptFragment` kiểm tra `currentStudent == null` khi mở | `KioskSessionManager` chỉ giữ 1 `onSessionEndedListener` duy nhất (`KioskSessionManager.kt:31`); khi chuyển trang hoặc back stack, listener có thể bị Fragment khác ghi đè (mất tự động về Home nếu Fragment giữ listener chưa chạy `onViewCreated` lại hoặc bị giữ tham chiếu cũ) | `KioskSessionManager.kt:31`, `:94-108`; `StudentProfileFragment.kt:25-29`, `:83`; `StudentTranscriptFragment.kt:31-35`, `:87` |

## 4. Race condition giữa analyzer, camera callbacks và UI

| Vị trí / Biến dùng chung | Cơ chế gây race condition | Dẫn chứng |
|---|---|---|
| `isProcessingFaceFrame` vs `runOnUiThread` của ML Kit | `detector.process` gọi `addOnSuccessListener` (chỉ mới **xếp hàng** lambda vào `runOnUiThread`, chưa thực thi ngay) rồi gọi ngay `addOnCompleteListener` đặt `isProcessingFaceFrame.set(false)`. Frame RGB kế tiếp có thể vào ML Kit và đẩy thêm lambda lên Main thread trước hoặc xen giữa lúc frame trước xử lý TFLite/đóng camera | `KioskCameraFragment.kt:1239`, `:1249`, `:1261-1264`, `:1522-1524` |
| `latestIrFrameBytes`, `latestIrTimestamp`, `latestIrWidth`, `latestIrHeight` | Camera A ghi `bytes` rồi `timestamp` trên callback thread IR; Main thread đọc 4 biến rời rạc (`latestIrWidth`/`Height` không `@Volatile`). Có thể ghép nhầm frame IR mới với timestamp cũ hoặc kích thước cũ | `KioskCameraFragment.kt:126-129`, `:1113-1114`, `:1143-1144`, `:1315-1318` |
| `frameCountA`, `frameCountB`, `faceDetectCount` | Tăng (`++`) từ các callback thread khác nhau, đọc và reset `= 0` từ `fpsRunnable` trên Main thread không dùng `AtomicInteger` | `KioskCameraFragment.kt:124`, `:135`, `:141`, `:267-273`, `:1141`, `:1221`, `:1263` |
| `closeCameraB()` cập nhật UI không qua `runOnUiThread` | `closeCameraB()` truy cập thẳng `binding` (`:2131-2134`), khác với `closeCameraA()` có bọc `runOnUiThread` (`:2113`). Nếu `onDetachDec` / `onDisConnectDec` gọi từ thread USB nền, sửa `TextView` trên non-UI thread có thể ném exception | `KioskCameraFragment.kt:401-405`, `:419-423`, `:2113-2118`, `:2124-2139` |

## 5. Xử lý lỗi (exception trong analyzer, camera ngắt, model load lỗi)

| Loại lỗi | Xử lý hiện tại trong code | Hệ quả / lỗ hổng | Dẫn chứng |
|---|---|---|---|
| Exception trong `processFaceDetectionFrame` | `try/catch` ở `:1251-1527` chỉ bọc tạo `InputImage` và gọi `detector.process`. Bên trong `runOnUiThread` (`:1264-1513`), chỉ `performFaceVerification` có `try/catch` (`:1839-1998`); còn `ParallaxMapper`, `classifyLiveness`, `recordSample` và nhánh `ENROLLMENT` **không có `try/catch`** | Exception bất ngờ trong liveness/enrollment/benchmark sẽ ném thẳng lên Main thread gây crash app | `KioskCameraFragment.kt:1251-1527`, `:1398-1498`, `:1839-1998` |
| Camera B (RGB) ngắt kết nối | `State.CLOSED`/`ERROR` chuyển về `CAMERA_CONNECTING` và clear overlay; `onDeviceDetached` gọi `closeCameraB()` | Không reset streak liveness/match; không bật lại nút/hướng dẫn retry rõ trên màn hình SV ngoài trạng thái `"Đang kết nối camera Kiosk..."` | `KioskCameraFragment.kt:726-734`, `:1190-1214`, `:2124-2139`, `:2211-2232` |
| Camera A (IR) ngắt kết nối | `closeCameraA()` xóa `latestIrFrameBytes = null`; `HYBRID_AND` từ chối vì thiếu tín hiệu IR | Kích hoạt `LIVENESS_FAILED` với cooldown tăng dần `2.5s -> 5s -> 15s` và thông báo `"Vui lòng nhìn thẳng và giữ yên"` dù lỗi là mất phần cứng camera IR | `KioskCameraFragment.kt:1441-1452`, `:2103-2122`; `AntiSpoofingEngine.kt:432-438` |
| `silentface.tflite` load lỗi | Ghi log console (`:381-382`); lúc runtime đặt **`isLivenessVerified = true`** (`:1460`) | **Fail-open toàn bộ liveness**, UI sinh viên không báo lỗi | `KioskCameraFragment.kt:380-383`, `:1396-1398`, `:1458-1461` |
| `mobilefacenet.tflite` load lỗi | Ghi log console (`:365-366`); `performFaceVerification` log rồi `return` (`:1816-1818`) | Trên màn hình SV không có thông báo lỗi model; UI đứng ở `DETECTING` (chờ đến khi hết idle 45s quay về Home) | `KioskCameraFragment.kt:364-367`, `:1815-1819` |

## 6. Kịch bản gây lỗi cụ thể

| ID | Vấn đề | Kịch bản tái hiện cụ thể |
|---|---|---|
| `UI-01` | Người mới bị phạt cooldown / kẹt `UNRECOGNIZED` của người trước | Người A đưa điện thoại spoofing 3 lần -> `livenessCooldownUntilMs` đặt `+15s` (`LIVENESS_FAILED`). Người A bước đi; `1s` sau sinh viên B bước vào đứng đúng vị trí -> `now < livenessCooldownUntilMs` (`:1376`) nên sinh viên B bị chặn tới `14s` dù không làm gì sai. Tương tự, nếu người A nhận `UNRECOGNIZED` (`4.5s`) rồi bỏ đi ngay, sinh viên B bước vào bị treo `UNRECOGNIZED` tới hết `4.5s` (`:1507`) |
| `UI-02` | Kẹt UI im lặng hoặc crash khi model/frame lỗi | Trường hợp A: thiếu/hỏng `mobilefacenet.tflite` nhưng DB đã có dữ liệu -> sinh viên đứng trước kiosk qua liveness, vào `DETECTING`, `performFaceVerification` return ở `:1818` mà không báo lỗi lên card trạng thái, đứng chờ 45s mới tự thoát về Home. Trường hợp B: thiếu/hỏng `silentface.tflite` -> liveness tự mở cửa (`:1460`). Trường hợp C: `OutOfMemoryError` hoặc exception kích thước mảng trong `classifyLiveness`/`cropFaceBitmap` ở nhánh Enrollment (`:1473-1487`, không `try/catch`) -> crash app trên Main thread |
| `UI-03` | Frame cũ ghi đè UI sau khi Camera B đóng hoặc đổi chế độ | Camera B gửi frame -> ML Kit đang xử lý thì USB Camera B bị rút (`onDeviceDetached` -> `closeCameraB()` xóa overlay, `State.CLOSED` đặt `CAMERA_CONNECTING`). Ngay sau đó ML Kit hoàn tất frame cũ và đẩy `runOnUiThread` chạy vào `:1264` -> vẽ lại `faceOverlayB` và đổi UI về `DETECTING`/`IDLE` dù camera đã ngắt (vì `runOnUiThread` chỉ check `_binding != null && !isShowingDisabledAccountDialog` mà không kiểm tra `mCameraB?.isCameraOpened() == true`) |
| `UI-04` | Dữ liệu nhận diện người trước tồn tại trên panel kỹ thuật & nguy cơ thread trong `closeCameraB` | Trong Tech Mode, người A được nhận diện -> `tvRecognitionResultB` hiện họ tên/MSSV người A (`:1945`). Người A rời đi -> mất mặt (`:1266-1281`) nhưng `tvRecognitionResultB` vẫn giữ nguyên thông tin người A. Đồng thời nếu USB ngắt gọi `closeCameraB()` từ thread nền không phải Main thread, lệnh sửa `binding.tvFaceStatusB.text` (`:2133`) có nguy cơ gây `CalledFromWrongThreadException` |
