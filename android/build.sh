#!/usr/bin/env bash
# 无 Gradle 构建：aapt2 + javac + d8 + zipalign + apksigner
set -euo pipefail
# CI 里用 ANDROID_SDK_ROOT，本地默认 /opt/android-sdk
SDK=${SDK:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}
JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}
BT="$SDK/build-tools/34.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
export PATH="$JAVA_HOME/bin:$PATH"

[ -x "$BT/aapt2" ] || { echo "缺少 build-tools 34.0.0：$BT"; exit 1; }
[ -f "$AJAR" ] || { echo "缺少 android-34 平台：$AJAR"; exit 1; }

VERSION=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml)
OUT="dist/meeko-etproxy_${VERSION}.apk"

rm -rf build dist
mkdir -p build/classes build/gen build/dex build/stage dist

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$AJAR" \
  --manifest AndroidManifest.xml -R build/res.zip \
  --java build/gen --auto-add-overlay

javac -nowarn -source 11 -target 11 -encoding UTF-8 -classpath "$AJAR" \
  -d build/classes $(find src build/gen -name '*.java')

"$BT/d8" --release --min-api 21 --lib "$AJAR" --output build/dex \
  $(find build/classes -name '*.class')

# 组装 APK：清单/资源来自 aapt2，dex 与内核二进制塞进包
cp build/base.apk build/unsigned.apk
mkdir -p build/stage/lib/arm64-v8a build/stage/lib/armeabi-v7a
cp libs/libeasytiercore.so build/stage/lib/arm64-v8a/libeasytiercore.so
cp libs/libeasytiercli.so build/stage/lib/arm64-v8a/libeasytiercli.so
cp libs/libhev-socks5-tunnel.so build/stage/lib/arm64-v8a/libhev-socks5-tunnel.so
cp libs/armeabi-v7a/libeasytiercore.so build/stage/lib/armeabi-v7a/libeasytiercore.so
cp libs/armeabi-v7a/libeasytiercli.so build/stage/lib/armeabi-v7a/libeasytiercli.so
cp libs/armeabi-v7a/libhev-socks5-tunnel.so build/stage/lib/armeabi-v7a/libhev-socks5-tunnel.so
cp build/dex/classes.dex build/stage/classes.dex
(cd build/stage && zip -q ../unsigned.apk classes.dex lib/arm64-v8a/libeasytiercore.so lib/arm64-v8a/libeasytiercli.so lib/arm64-v8a/libhev-socks5-tunnel.so lib/armeabi-v7a/libeasytiercore.so lib/armeabi-v7a/libeasytiercli.so lib/armeabi-v7a/libhev-socks5-tunnel.so)

# -p：让未压缩的 .so 按页对齐。之前少了 -p，国产 ROM 装包会直接报「解包错误」。
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

if [ ! -f meeko.keystore ]; then
  echo "警告：没找到 meeko.keystore，会临时生成一个——用它签的包和设备上已装版本签名不一致，覆盖升级会失败" >&2
  keytool -genkeypair -v -keystore meeko.keystore -storepass meeko123 -keypass meeko123 \
    -alias meeko -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Meeko, OU=Meeko, O=Meeko, L=Zhangzhou, S=Fujian, C=CN" >/dev/null 2>&1
fi

"$BT/apksigner" sign --ks meeko.keystore --ks-pass pass:meeko123 --key-pass pass:meeko123 \
  --ks-key-alias meeko --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT" build/aligned.apk

"$BT/apksigner" verify --print-certs "$OUT" | head -3
sha256sum "$OUT" | tee "$OUT.sha256"
ls -lh "$OUT"
