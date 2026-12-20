# GameModStudio — Project Engineering Rules (`AGENTS.md`)

Tài liệu quy chuẩn bắt buộc cho mọi agent và developer làm việc trên repository **GameModStudio** (Android Game Translation, Event Inspector, Value Modder & PC-Game Runner kiểu MTool).

## 1. Kiến trúc Đa Module & Ranh giới Phụ thuộc (Strict Dependency Rules)
- `:core-model` — **Pure Kotlin JVM only**. Tuyệt đối KHÔNG import `android.*` hay `androidx.*`.
- `:core-parser` — **Pure Kotlin JVM** (cùng interface JNI cho `rust-core`). Không phụ thuộc UI hay Room. Mọi parser phải có unit test chạy được trên JVM không cần emulator.
- `:core-db` — Room + SQLite FTS. Chỉ phụ thuộc `:core-model`.
- `:feature-*` (`feature-translator`, `feature-modder`, `feature-exporter`, `feature-runner`) — Chỉ phụ thuộc `:core-*`. **Cấm** một module `feature-*` phụ thuộc trực tiếp vào `feature-*` khác; điều phối qua `:app`.
- `rust-core/` — Native Rust JNI library (`libgamemod_core.so`) cho giải nén `.wolf` (DXArchive), parse binary `.mps`/`.dat` và giải nén archive lớn.

## 2. Nguyên tắc Hiệu năng "Zero-Lag" trên Điện thoại
1. **Không bao giờ xử lý file nặng trên Main Thread:** Mọi thao tác đọc/ghi ZIP, APK, JSON lớn, `.wolf`, `.mps`, `.dat` phải chạy trên `Dispatchers.IO` hoặc Rust native thread.
2. **Không đọc trực tiếp SAF (`content://`) lúc đang chơi hoặc cuộn danh sách:** Khi import game, sao chép/giải nén vào bộ nhớ nội bộ ứng dụng (`filesDir/workspaces/<projectId>`) hoặc cache có chỉ mục.
3. **Không nạp toàn bộ hội thoại vào RAM:** Mọi danh sách thoại (`TranslationEntry`), biến (`GameValueRecord`), và Event (`EventNode`) phải lưu trong **SQLite (Room)** và hiển thị bằng **Paging 3 + `LazyColumn` có stable `key`**.
4. **Live Hook WebView không được dùng vòng lặp quét (`setInterval`):** Chỉ dùng monkey-patch hướng sự kiện + tra cứu `Map` độ phức tạp $O(1)$ để giữ 60 FPS ổn định.

## 3. An toàn Dữ liệu Game & Bảo toàn Mã Điều Khiển
- **Cấm làm hỏng file gốc:** Luôn sao lưu hoặc ghi bản patch ra bản sao/workspace nội bộ; không ghi đè phá hủy thư mục gốc của người dùng nếu chưa có bước backup.
- **Bảo vệ Control Codes bắt buộc:** Mọi chuỗi đi qua AI/Machine Translation phải đi qua `ControlCodeProtector.mask()` trước và `ControlCodeProtector.unmask()` sau để bảo toàn `\C[n]`, `\N[n]`, `\V[n]`, `\cself[...]`, `\cdb[...]`, `%s`, `{0}`, `\n`.
- **Tính tương thích MTool:** Hỗ trợ xuất/nhập định dạng `ManualTransFile.json` (key = chuỗi gốc, value = chuỗi dịch).

## 4. Bản quyền & An toàn Runtime (BYO Runtime Policy)
- **Tuyệt đối KHÔNG nhúng** binary mã nguồn đóng của bên thứ ba (như `Browser Woditor` / `woditor.wasm`, asset game có bản quyền, hay keystore bí mật) vào mã nguồn Git hoặc APK phát hành.
- Với WOLF RPG playback trên WebView, chỉ triển khai giao diện **Bring-Your-Own-Runtime (BYO)** cho phép người dùng tự nạp gói runtime hợp pháp của họ vào máy.

## 5. Bộ Project Skills Tự động Kích hoạt (`.agents/skills/`)
- `game-engine-formats` — Kích hoạt khi viết/sửa parser, exporter, hoặc bảo vệ control code cho RPG Maker MV/MZ, Wolf RPG, Ren'Py, APK, MTool JSON.
- `android-compose-zerolag` — Kích hoạt khi viết UI Jetpack Compose, ViewModel, Room/FTS, Paging 3.
- `rust-ndk-jni` — Kích hoạt khi làm việc với `rust-core/`, `cargo-ndk`, JNI bridge `.so`.
- `apk-webview-modding` — Kích hoạt khi xử lý APK unpacking/signing, `NanoHTTPD`, WebView Runner, JS Hook, hoặc BYO Browser Woditor.

## 6. Quality Gate & Sổ cái Kiểm chứng
- Mọi logic lõi nhạy cảm (`ControlCodeProtector`, `RpgMakerParser`, `WolfBinaryParser`, `GamePatchExporter`, `ApkSigner`) phải được đăng ký và duy trì trạng thái `VERIFIED` trong `verify/ledger.tsv`.
- Không bao giờ commit `.codegraph/`, `*.db`, `local.properties`, `*.jks`, `*.apk`, `.env`.
- Cập nhật trạng thái tiến độ ngắn gọn tại `docs/PROGRESS.md` sau mỗi milestone lớn.
