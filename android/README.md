# Meeko 转发（Android）

只有两个功能：EasyTier 组网 + 动态端口代理。

## 用法

1. 打开 App，填网络名称、网络密钥、初始节点（可留空），控制端口默认 **8666**；
2. 点「启动」，保持前台服务（锁屏时允许后台运行）；
3. 电脑和手机在同一 WiFi，浏览器访问：

```
http://<手机IP>:8666/192.168.3.3:80
```

手机上也可以当 HTTP 代理用：电脑代理设置填 `<手机IP>` + 端口 `8666`，之后照常访问虚拟网络里的地址。

## 实现

- 内置 `easytier-core` 静态二进制（`libs/libeasytiercore.so`，arm64-v8a / armeabi-v7a 各一份，安装时由系统释放到 native lib 目录后执行），参数：`--no-tun true --ipv4 10.126.126.126 --socks5 1080 --listeners udp://0.0.0.0:11010`，不创建 TUN，不需要 VpnService 权限；
- 转发由纯 Java 的 HTTP 代理实现（`HttpProxy.java`），出站连接走本机 `127.0.0.1:1080` 的 EasyTier SOCKS5，目标地址从路径里解析，所以任意 `IP:端口` 都能转发，浏览器跳转会改写成前缀形式；
- `ProxyService` 是前台服务，持有 WakeLock/WiFiLock，日志回显在内置日志区（最近 300 行）。

## 构建（无 Gradle）

需要 JDK 17 + Android SDK（build-tools 34、platform android-34）：

```sh
SDK=/opt/android-sdk ./build.sh
# 产物 dist/meeko-etproxy_<版本>.apk
```

`build.sh` 依次执行 aapt2 → javac → d8 → 塞入 dex 与内核二进制 → zipalign → apksigner（首次会生成 `meeko.keystore`）。
