#!/usr/bin/env bash
# Tải từ PyPI (đúng phiên bản, kiểm tra SHA-256) rồi build thư viện phát âm cho Android arm64.
set -euo pipefail
# Thư mục đích tính theo nơi gọi script; mặc định là app thử.
here=$(cd "$(dirname "$0")" && pwd)
dest=$(realpath -m "${1:-$here/app/src/main}")
cd "$here"
work=$(mktemp -d)
pip download --no-deps --no-binary :all: sea-g2p==0.13.1 -d "$work"
pip download --no-deps --only-binary :all: --python-version 3.12 vieneu==3.9.2 -d "$work"
sha256sum -c <<SUMS
324b93f0ca7782ec796e521ba74c80423e76844d9ea5ca9d30f15e8b538665bc  $work/sea_g2p-0.13.1.tar.gz
a1c48286f01bfb23dcf6f08de7a5d6f1e18f4fa94517a7e56cf7b6e4209b7f4a  $work/vieneu-3.9.2-py3-none-any.whl
SUMS
tar xzf "$work/sea_g2p-0.13.1.tar.gz" -C "$work"
src="$work/sea_g2p-0.13.1"
mkdir -p "$dest/assets" "$dest/jniLibs/arm64-v8a"
cp "$src/python/sea_g2p/sea_g2p.bin" "$dest/assets/"
unzip -p "$work/vieneu-3.9.2-py3-none-any.whl" vieneu/assets/voices_v3_nano.json > "$dest/assets/voices.json"

rustup target add aarch64-linux-android
ndk="${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
(cd "$src" && cargo build --release --locked --no-default-features --features capi --target aarch64-linux-android)
cp "$src/target/aarch64-linux-android/release/libsea_g2p_rs.so" "$dest/jniLibs/arm64-v8a/"
