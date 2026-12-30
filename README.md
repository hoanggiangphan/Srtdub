# SRT Lồng Tiếng

Chuyển phụ đề `.srt` thành `.mp3` lồng tiếng khớp thời gian bằng giọng offline VieNeu-TTS v3 Nano + FFmpegKit.

## Build APK bằng GitHub Actions
1. Tạo tài khoản GitHub, bấm **New repository** (nên chọn *Private*, không thêm README).
2. Trên máy tính, giải nén file zip, mở terminal trong thư mục `SrtDub`:
   ```bash
   git init -b main
   git add .
   git update-index --chmod=+x gradlew
   git commit -m "SrtDub"
   git remote add origin https://github.com/<tên-bạn>/<repo>.git
   git push -u origin main
   ```
   Không quen git: dùng **GitHub Desktop** (Add local repository → Publish).
   Phải có đủ thư mục ẩn `.github`, nếu thiếu thì Actions không chạy.
3. Mở tab **Actions** → **Build APK**, chờ dấu ✓ xanh (thường vài phút).
4. Bấm vào lần chạy đó → mục **Artifacts** → tải `app-debug` (file zip).
5. Trên điện thoại: đăng nhập GitHub bằng trình duyệt, tải, giải nén, mở `app-debug.apk`,
   cho phép "Cài ứng dụng không rõ nguồn".

Mỗi lần build, khóa ký debug khác nhau: muốn cài bản mới phải **gỡ bản cũ** (mất API key, cache, chỉnh sửa).

## Sử dụng
1. **Cài đặt** → **Tải model giọng** (một lần, khoảng 280 MB) → chọn giọng → **Lưu**.
2. **Chọn .srt**. Dòng bắt đầu bằng `Nam:` / `Nữ:` được gán vai sẵn; còn lại mặc định Nữ.
3. Sửa vai, lời, thẻ `[cười]` `[thở dài]` `[hắng giọng]`. **Nghe thử** từng lượt.
4. **Xuất MP3** → lưu trong `Downloads/SrtDub` hoặc `Music/SrtDub`.

Tạo giọng chạy trên máy, không cần API key. Tự phân vai bằng video là tùy chọn, cần Gemini API key
và gửi lời thoại / khung hình lên Google.

Model và sea-g2p dùng giấy phép Apache-2.0. Khi tự build, chạy `bash vieneu-test/prepare.sh app/src/main`
trước (cần Android NDK và Rust). APK chỉ hỗ trợ arm64.

## Tự động thuyết minh video
Nhập Gemini API key → **Chọn video** → **Tự động thuyết minh video**. Gemini lấy lời (chữ trên hình hoặc tiếng nói)
và dịch, VieNeu đọc, app lưu MP4 vào `Downloads/SrtDub`. Video được gửi lên Google rồi xóa sau khi đọc xong.

## Clone giọng
Cài đặt → **Chọn file âm thanh** (5–10 giây, một người, ít ồn) → đặt tên → **Tạo giọng clone**.
Lần đầu cần mạng để tải thêm bộ clone. Chỉ clone giọng của bạn hoặc của người đã đồng ý.

## FFmpegKit
FFmpegKit gốc (`com.arthenica`) đã ngừng và bị gỡ khỏi Maven Central. Dự án dùng fork cộng đồng
`dev.ffmpegkit-maintained:ffmpeg-kit-audio:8.1.9` (LGPL-3.0, API giữ nguyên, có libmp3lame,
bản APK này chỉ đóng gói `arm64-v8a`). Đây là bên thứ ba, không phải tác giả gốc.

**Dự phòng** nếu không tải được: đặt một file `.aar` FFmpegKit có libmp3lame (tải từ
https://github.com/ffmpegkit-maintained/ffmpeg/releases hoặc tự build) vào `app/libs/`.
Gradle sẽ tự dùng file đó thay cho Maven. Chỉ dùng AAR từ nguồn bạn tin tưởng.

## Cách khớp thời gian
- Mỗi dòng phụ đề đọc riêng, bắt đầu đúng mốc thời gian của nó.
- Cắt lặng đầu/cuối, rút khoảng nghỉ dài, `loudnorm=I=-16:TP=-1.5:LRA=8`.
- Dài hơn khung của câu thì tăng tốc nhẹ (tối đa 1,25x); sắp đè câu sau mới tăng tiếp. Quá 2x thì cắt đuôi và báo số lượt.
- Trộn theo nhóm 24 đoạn bằng `adelay` + `amix=normalize=0`, xuất MP3 192 kbps 44,1 kHz stereo.

## Lỗi thường gặp
- `HTTP 429`: hết hạn mức. App tự thử lại; nếu hết hạn mức ngày thì chạy tiếp sau, cache vẫn còn.
- `HTTP 404` / model không tồn tại: đổi **Model TTS** hoặc **Model phân vai** trong Cài đặt.

## Giọng offline (VieNeu-TTS v3 Nano)

Cài đặt → chọn **VieNeu (offline)** → **Tải model offline** (một lần, khoảng 280 MB). Sau đó tạo giọng không cần API key.
Model và sea-g2p dùng giấy phép Apache-2.0. Khi tự build, chạy `bash vieneu-test/prepare.sh app/src/main` trước (cần Android NDK và Rust). APK chỉ hỗ trợ arm64.
