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
  看门狗 2 秒巡检：内核掉线按指数退避重启（最多 30 秒），20 秒没监听 SOCKS5 判定卡死直接重启，
  TCP 18 秒没连上节点自动换 UDP；
  被划掉任务后用 AlarmManager + JobScheduler 定时拉回；开机 / 应用更新自启；一键申请电池优化白名单。
- 不建 TUN、不申请 VpnService，所以不需要 VPN 授权，也不影响手机其他 App 的网络。

## 状态怎么算「连上了」

- **入网**（绿点）：内核真的拿到了 peer（`easytier-cli peer` 里出现其他节点）或分配到虚拟 IP。
- **未入网**（黄点）：进程在跑但还没拉上节点，卡片直接写「未入网 · 正在连节点…」并给出原因，
  不会再出现「地址填错了还显示已连接」。
- **内核未运行**（灰点）/ **启动失败**（红字）。

初始节点保存时就校验：`bm35.cn:11010`、`tcp://bm35.cn:11010`、`udp://…`、`ws://…:11011/路径` 都行，
写成 `http://…`、端口不是数字、端口越界会当场报错，不会丢给内核默默失败。

## 使用

1. 添加网络组：显示名称（对外显示用）、网络名称、网络密钥、初始节点（可留空）。
2. 控制端口默认 8666（浏览器禁用 6665-6669 等端口，别用）。
3. 启动后，同网段电脑访问 `http://手机IP:8666/192.168.3.3:80`。

## 构建

APK 由 GitHub Actions 统一构建：[`android-apk.yml`](../.github/workflows/android-apk.yml)。
推 `android-v*` 标签即构建 + 发布到 Release（APK + `SHA256SUMS.txt`），也可以手动触发只构建。

本地构建（无 Gradle）：

```
cd android
SDK=/path/to/android-sdk ./build.sh   # build-tools 34.0.0 + platform android-34
./test/run.sh                          # 联网状态判定 + 初始节点解析的回归用例
```

签名用仓库里的 `android/meeko.keystore`（口令 `meeko123`，alias `meeko`）。
**这个密钥故意入库**：APK 改由 CI 构建后签名必须固定，否则手机上的版本无法覆盖升级。
