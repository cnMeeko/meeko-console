# 内置 tun2socks（libhev-socks5-tunnel）

VPN 模式靠它把 TUN 里的包转给本机 SOCKS5。产物已经入库（`android/libs/` 与 `android/libs/armeabi-v7a/`），
平时打 APK 不需要 NDK；只有升级这个库时才要重新编。

来源：[heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)（MIT），
`src/hev-jni.c` 会按 `PKGNAME` / `CLSNAME` 注册 JNI 方法，所以必须用下面这两个宏编译，
否则 `System.loadLibrary` 会在 `JNI_OnLoad` 阶段失败。

```bash
git clone --recurse-submodules https://github.com/heiher/hev-socks5-tunnel.git
cd hev-socks5-tunnel
$ANDROID_NDK/ndk-build \
  NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=./Android.mk NDK_APPLICATION_MK=./Application.mk \
  APP_ABI="arm64-v8a armeabi-v7a" APP_PLATFORM=android-21 \
  APP_CFLAGS="-O3 -DPKGNAME=com/meeko/etproxy -DCLSNAME=EtVpnService"
cp libs/arm64-v8a/libhev-socks5-tunnel.so     <repo>/android/libs/libhev-socks5-tunnel.so
cp libs/armeabi-v7a/libhev-socks5-tunnel.so   <repo>/android/libs/armeabi-v7a/libhev-socks5-tunnel.so
```

验证符号：

```bash
llvm-nm -D --defined-only libs/arm64-v8a/libhev-socks5-tunnel.so | grep JNI_OnLoad
```

Java 侧对应 `EtVpnService` 里的四个 native 方法：`TProxyStartService(String,int)`、
`TProxyStopService()`、`TProxyIsRunning()`、`TProxyGetStats()`。