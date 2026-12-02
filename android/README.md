# EasyTier面板（Android）

一个 App 只做两件事：**EasyTier 组网** + **动态端口转发**，和飞牛 meeko-console 的转发逻辑同款。

## OTA 升级

- 「版本更新」卡片点检查更新：走 GitHub Releases（tag `android-v*`），比较版本号后下载 APK，
  用内置 `ApkProvider` 交给系统安装器（签名一致，可直接覆盖升级）。
- 网络不通时：先直连 → 再用手填的「更新代理」（`http://` 或 `socks5://`）→ 若转发服务在跑，
  最后还会借用本机控制端口，走 EasyTier 虚拟网络出去。
- 下载会核对 Release 里的 `SHA256SUMS.txt` 和文件大小，避免半包。

## 能力

- 多组网络并存：每组独立显示名称、网络名称、网络密钥、初始节点，自动分配独立本地 SOCKS5 端口与 RPC 端口。
- 网络参数覆盖 EasyTier CLI：peers / ipv4 / dhcp / proxy-networks（子网代理）/ listeners（监听端口）/ mtu /
  multi-thread / private-mode / latency-first / disable-p2p / p2p-only / exit-nodes / enable-exit-node / disable-encryption。
- 转发层：`http://手机IP:控制端口/目标IP:端口/路径`，另可把手机当 HTTP 代理（含 CONNECT，能上 HTTPS）。
  多组网络时按顺序尝试各自的 SOCKS5，哪组通就走哪组。
- 前台服务 + 常驻通知（重连 / 停止两个动作）；PARTIAL_WAKE_LOCK + 高性能 WifiLock；
  看门狗 3 秒巡检，内核掉线自动重启（指数退避，最多 30 秒）；
  被划掉任务后用 AlarmManager + JobScheduler 定时拉回；开机 / 应用更新自启；一键申请电池优化白名单。
- 不建 TUN、不申请 VpnService，所以不需要 VPN 授权，也不影响手机其他 App 的网络。

## 使用

1. 添加网络组：显示名称（对外显示用）、网络名称、网络密钥、初始节点（可留空）。
2. 控制端口默认 8666（浏览器禁用 6665-6669 等端口，别用）。
3. 启动后，同网段电脑访问 `http://手机IP:8666/192.168.3.3:80`。

## 构建（无 Gradle）

```
./build.sh
```

依赖：`aapt2` / `javac(17)` / `d8` / `zipalign` / `apksigner`，SDK 默认 `/opt/android-sdk`（build-tools 34.0.0）。
签名用仓库根目录外的 `meeko.keystore`（口令 `meeko123`，alias `meeko`），首次构建自动生成。
