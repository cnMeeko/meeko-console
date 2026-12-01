# 更新日志

版本号以仓库根目录的 [`VERSION`](./VERSION) 为准，镜像标签由 CI 自动按该版本生成。

## 0.3.26 — 2026-12-02

### 修复

- **仍然停不下来 / 一直「已停止」**：0.3.25 只按 pid 文件和 `easytier-core` + `1588x` 关键字清残留，两种情况会漏：
  - 残留内核是用旧路径（例如升级前的 `target/bin/easytier-core`）起的，命令行里没有 `--rpc-portal`，关键字匹配不上
  - 端口其实被**别的进程**占着，典型是以前 Docker 版留下的 `docker-proxy`，杀内核根本没用
  现在启动前会直接读 `/proc/net/{tcp,tcp6,udp,udp6}` 找出谁在监听配置里的端口（默认 11010），再到 `/proc/*/fd` 对上 pid：
  - 如果是我们自己的 `easytier-core`（没写 rpc 门户，或写的正好是 15888–15895），先 SIGTERM 再 SIGKILL 清掉
  - 如果是别的程序，不再 spawn 出去让它 bind 失败，而是直接把「端口 11010 被 pid N（进程名）占用」写进面板状态，Docker 旧版会额外提示 `docker rm -f` 旧容器
  - 连续 6 次「启动即退出」后暂停自动重启，避免日志无限刷「第 N 次重启」，人工点「启动」可重试
  - 只在 `--rpc-portal` 明确指向别的端口时才视为「另一个独立实例」，不动它

## 0.3.25 — 2026-12-01

### 修复

- **EasyTier 会自己停止**：根因是 `easytier-core` 作为面板子进程，在面板重启、升级、停止时残留下来，继续占着监听端口（默认 11010）和 rpc 门户 15888；新起的进程 bind 失败立刻退出，面板就一直显示「已停止」。
  - 启动前先按 `console-data/easytier/core.pid` 结束残留进程，Linux 上再扫 `/proc` 兜底清理走同一 rpc 门户的旧内核
  - rpc 门户被占用时自动换到 15889-15895 里能绑的端口
  - 内核异常退出后按 3/5/10/20/30 秒退避自动重启，运行满 60 秒重置计数
  - 面板状态显示「上次退出 code=… / 正在自动重启」；飞牛 `cmd/main stop`、`upgrade_init`、`uninstall_init` 连带清理 `easytier-core` 与 `npc`

### 优化

- **飞牛安装包精简**：`node`（120MB）与 `caddy`（51MB）在包内改存为 `.xz`，其余二进制去掉符号表。构建后再 strip，fpk 从 **76MB 降到约 54MB**（约 -30%）。安装回调、`cmd/main start`、`runner.sh` 三级兜底自动解压；解压工具缺失时退化到 `xzcat` / `busybox xzcat`，仍不可用会把原因写进安装日志与应用日志，不会静默失败。

## 0.3.24 — 2026-12-01

### 新增

- **显示全部已连接节点**：EasyTier 卡片新增「已连接节点」区域，列出本机与所有对端的主机名、虚拟 IP、网段、延迟、丢包、隧道协议、上下行流量、对端内核版本，并用彩色标签区分 **P2P / 中继 / 本机**。每 8 秒自动刷新，也可手动点「刷新」。
- **面板显示内核版本**：EasyTier 卡片标题旁显示当前 `easytier-core` 版本（如 `2.6.4-8428a89d`），顶部仍是面板自身版本徽标，两者分开，一眼能看出面板和内核各是什么版本。
- 新增接口 `GET /api/ssl-console/easytier/peers`，通过自带的 `easytier-cli` 读取节点列表；读不到时只提示原因，不影响组网本身。

### 优化

- **基础设置精简到 4 项**：只保留「网络名称、网络密码、虚拟 IPv4 地址（留空 = DHCP）、初始节点（可加多个）」，主机名与监听地址移入「进阶参数」，界面不再一上来就一堆选项。
- 新增 `ET_CORE_BIN` / `ET_CLI_BIN` / `ET_RPC_PORTAL` 环境变量，飞牛包直接指到 `$APP_ROOT/bin/` 下的自二进制；RPC 固定 `127.0.0.1:15888`，不对外暴露。
- 镜像与飞牛包都补入 `easytier-cli`（不再只有 `easytier-core`），并加入架构校验。

## 0.3.23 — 2026-12-01

### 新增

- **虚拟 IP 留空自动 DHCP**：不填虚拟 IP 时自动带 `--dhcp true`，由服务端（EasyTier 内置 DHCP）分配虚拟 IP，适合多台设备批量入网；填了 IP 就走固定分配。勾了「不创建 TUN 设备」时不加 `--dhcp`（没用）。
- **面板显示当前版本**：顶部标题右侧新增版本徽标（如 `v0.3.23`，取自服务端 `VERSION`），与 EasyTier 卡片里的内核徽标（如 `v2.6.4`）分开显示，一眼能看出面板版本和当前跑的 `easytier-core` 版本。飞牛包里该版本号由 CI 在打包时写进 `runner.sh`，不会出现占位符。

## 0.3.22 — 2026-12-01

### 新增

- **EasyTier 初始节点改为可添加多个**：原来的单行输入换成动态列表，每行独立选协议（自动 / tcp / udp / ws / wss / quic / wg / ring / faketcp）并填地址，可随时增删。只填 `1.2.3.4:11010` 时自动按 tcp 补协议前缀——`easytier-core` 本身要求带 scheme，裸 `host:port` 会被当成相对 URL 解析失败。
- **EasyTier 高级设置（可折叠）**，功能开关全部用复选框：私有模式、不创建 TUN、禁用 P2P、延迟优先、多线程、QUIC 代理、KCP 代理、关闭加密、不使用 IPv6、禁用 UPnP、子网代理走系统内核、不监听端口、允许作为出口节点、魔法 DNS。
- **端口转发**：勾选后按行填 `协议://监听地址:端口/目标虚拟地址:端口`（对应 `--port-forward`，支持多条），面板侧做格式校验。
- **进阶参数**：子网代理 `--proxy-networks`、出口节点 `--exit-nodes`、SOCKS5 `--socks5`、MTU `--mtu`、压缩 `--compression`、连节点默认协议 `--default-protocol`。
- 旧配置向后兼容：之前存成逗号分隔字符串的 `peers` 会自动迁移成列表。

### 说明

- 上述参数已用 easytier-core v2.6.4 实际跑过一遍（含 `--port-forward` 与全部开关），参数全部被接受，无未知参数报错。

## 0.3.21 — 2026-12-01

### 修复

- **安装时报「缺少内置 node」装不上**：飞牛不同版本给 `$TRIM_APPDEST` 的指向不一致（有的给应用根，有的给 `target`），旧脚本写死 `$TRIM_APPDEST/bin/node` 导致找不到。现在 `cmd/main`、`install_init`、`install_callback`、`upgrade_*`、`uninstall_init` 统一改成按候选路径逐个探测（`$TRIM_APPDEST` → `$TRIM_APPDEST/target` → 脚本所在目录的 `../target` → `/var/apps/<app>/target` → `/var/apps/<app>`），取第一个真正存在 `bin/node` 的目录。
- 安装阶段的检查不再直接失败：找不到 node 只写提示，安装继续；真跑不起来时把具体路径写进 `shares/meeko-console-client/logs/meeko.log`，一眼能看出是路径问题还是架构不符。
- `runner.sh` 在应用内 `bin/node` 不可执行时回退到系统 `node`，并在启动日志里说明用了哪个。
- 升级/卸载时先按进程名清理旧进程，避免路径变化后旧进程残留占着 9443。

## 0.3.20 — 2026-12-01

### 变更

- **飞牛客户端版改为原生应用**：包内直接内置 node 运行时、Caddy、`easytier-core`、`npc`，由 `cmd/main` 在宿主机拉起进程，不再依赖飞牛的 Docker 容器能力。数据仍在 `meeko-console-client` 共享目录，升级自动接回。
- 修正桌面图标名被拼接版本号的问题：CI 之前会把版本号写进 `app/ui/config` 的 title，现在应用显示名固定为「Meeko 面板」。
- 新增 **FnDepot / Moo 应用源**：仓库根提供 `fnpack.json`（V2 规范）与 `moo.json`，CI 在发版后自动回写版本号、sha256 与包大小，可直接把仓库地址当源添加。
- 新增 **OpenWrt / iStoreOS 安装包（IPK）**：`OWRT/` 工程 + `.github/workflows/openwrt-ipk.yml`，x86 与 arm 各一份，用 Docker 容器（host 网络）跑同一镜像。
- README 补「加到 FnDepot / Moo」「OpenWrt 安装」「原生版运行与排障」三节。

## 0.3.19 — 2026-12-01

### 变更

- 手机端 / 窄屏（≤640px）的页签栏重排：原来的横排 5 个页签在手机上会被挤出屏幕，现在改成两列网格（最后一项占满整行），一屏看全，激活项蓝色高亮加投影；桌面端布局不变。
- 窄屏下页面边距、标题字号一并收窄，内容区更宽。
- 页签切换后若页签栏仍处于溢出状态，会自动把激活项滚到可视区域中间（桌面超长时兜底）。

## 0.3.18 — 2026-12-01

### 变更

- 客户端版不再把 EasyTier 卡片叫「服务端」：标题按版本显示 **EasyTier 客户端**，说明文字与页内提示也一起切换（填网络名、密码、可选虚拟 IP/对端即可加入组网）。服务端版仍显示「EasyTier 服务端」，行为不变。

## 0.3.17 — 2026-12-01

### 新增

- **飞牛 fnOS 原生应用（客户端版）**：仓库根新增 `FN/` 打包工程，产出 `.fpk`，在飞牛应用中心「手动安装」即可用，桌面图标点开就是面板（iframe 窗口）。CI 同时出 x86 / arm 两份，推 tag 后自动挂到 Release。
- 客户端版复用同一个镜像，但换了一套默认值：`MEEKO_EDITION=client`、面板 9443、HTTPS 站点 8443（绕开飞牛自带的 443）、七牛备份对象前缀默认 `ssl-console-client-backup/`。
- **NPS 客户端（npc）**：面板新增「NPS 客户端」页，填服务端地址 + vkey + 连接方式（tcp/udp/ws/wss/kcp）即可把本机挂到远端 NPS，日志与启停都在面板里；客户端版启动时自动拉起，服务端版仍然跑内置 NPS 服务端。
- 镜像内新增 `npc` 二进制（与 `nps` 同版本、同架构），Dockerfile 一并下载。
- `Caddyfile` 的 HTTPS 监听端口改为 `{$MEEKO_HTTPS_PORT:443}`，装在占用 443 的 NAS 上可以改端口。
- 新增 `.github/workflows/fnos-fpk.yml`：matrix 打包 x86 / arm，校验 manifest 里的 `platform`，tag 触发时上传到 Release。

### 变更

- 镜像内置一份 `Caddyfile` / `domains.caddy`，客户端版不必再挂载配置文件。

## 0.3.16 — 2026-11-30

### 新增

- **面板显示 EasyTier 当前内核版本**：EasyTier 卡片标题右侧新增版本徽标（如 `2.5.0`），来源是镜像内 `easytier-core --version`，后端读取一次后缓存，不会每次刷新都 fork 进程。拿不到版本号时徽标自动隐藏，不影响其它功能。
- 新增 `auto-update.sh`：服务器侧每日检查 GHCR `latest`，镜像有变化才重建容器，把「上游换内核 → CI 重建镜像 → 服务器更新容器」补成闭环。
- 配合 `easytier-watch.yml` 使用：徽标显示的是**当前跑着的内核**，上游一旦更新并触发重建，重新部署后面板里的版本号会跟着变。

## 0.3.15 — 2026-11-30

### 新增

- **EasyTier 内核自动跟随**：新增 `.github/workflows/easytier-watch.yml`，每天（北京时间 11:17）检查一次上游 `easytier/easytier:latest` 的镜像 digest。digest 变化说明上游真的换了内核，此时自动更新 `.github/easytier-baseline` 并主动触发 `docker-build.yml` 重建镜像；没变化则直接跳过，不占用 Actions 额度。
- `docker-build.yml` 新增「解析 EasyTier 内核基线」步骤，把基线值解析成 `FROM easytier/easytier@sha256:…` 钉进构建，同一版本镜像可复现；仓库 Variables 里配置了 `EASYTIER_IMAGE` 时以变量优先（方便国内加速源）。

### 修复

- **七牛云 Kodo 备份全链路**：上传遇 `incorrect region` 时自动从响应里提取 `up-*.qiniup.com` 切换区域并重试；列表跨区域遍历；下载域名拒绝写入 `up-*` / `rsf-*` 等接口域名；恢复支持 http 下载域名与一次 3xx 跳转；证书失效给出明确提示。
- **Caddy 与宿主机 nginx 争用 80 端口**：`Caddyfile` 全局块改用 `http_port 8980` + `auto_https disable_redirects`，勾选 HTTP→HTTPS 跳转不再 `bind: address already in use`。

## 0.3.13 — 2026-11-29

### 新增

- **SSL 证书域名支持 HTTP→HTTPS 重定向**：添加 / 编辑域名时，反代地址下方新增「访问 HTTP 时重定向到 HTTPS（301）」开关。勾选后为该域名额外生成 `http://域名` 站点并跳转到 `https://域名`（路径和查询串原样保留）；未勾选时仍不监听 80，沿用 `Caddyfile` 全局的 `auto_https disable_redirects`。
- **保存域名后立即重载 Caddy**：面板直接反馈重载结果，无需等轮询 reloader 的 2 秒间隔。勾选重定向而宿主机 80 端口被 nginx / 宝塔面板占用时，保存时就会提示 `bind: address already in use` 之类的错误，不再静默失败；重载失败不影响旧配置继续运行，entrypoint 的轮询 reloader 仍会兜底重试。

### 优化

- 域名列表的元信息新增 `HTTP→HTTPS` 标记，便于一眼看出哪些域名开了跳转。
- **`Caddyfile` 全局块默认带上 `http_port 8980`**：宿主机 80 被 nginx / 宝塔面板占用时，Caddy 的 HTTP 跳转站点改听 8980，勾选重定向不会再因 `bind :80` 失败，也避免了「配置写进去、容器一重启 Caddy 起不来、443 全挂」的隐患。80 上的跳转此时由占用方（nginx）执行。
- README 补充宿主机 80 被占用时的推荐做法：nginx 跳转列表按面板 `domains.json` 自动同步（`/root/meeko-redirect-sync.sh` + cron），新增域名不用再手改 nginx。

## 0.3.12 — 2026-11-28

### 优化

- **忘记账号密码的指令改为固定重置为 `admin` / `admin`**：不再需要手动把占位符换成自己的账号密码，弹窗里那条 `docker exec` 直接执行完，账号和密码就都是小写的 `admin`。登录后到「修改账号」里再改成自己的密码即可，README 对应说明同步更新。

## 0.3.11 — 2026-11-28

### 新增

- **登录页「忘记账号密码？」**：点开弹窗说明账号存储位置（容器内 `/console-data/account.json`，只保存加盐哈希，无法找回原密码），并给出在服务器终端执行的 `docker exec` 重设指令，把指令里的账号和密码换成自己的即可。
  - 指令执行后立即生效、无需重启容器，改完直接回登录页用新账号登录。
  - 弹窗带「复制指令」，容器名不是 `meeko-console` 时按 `docker ps` 的实际名字替换，compose 部署也可用 `docker compose exec console` 形式。

## 0.3.10 — 2026-11-28

### 优化

- **标题下的说明随页签切换**：主标题下面那行说明不再固定写 SSL 证书的申请方式，而是跟随当前页签变化——DDNS 讲更新机制、SSL 讲证书签发续期、EasyTier 讲组网服务端、NPS 讲桥接与端口映射、备份讲本地与七牛云备份范围。

## 0.3.9 — 2026-11-28

### 优化

- **页签顺序调整**：改为「DDNS 动态解析」在前、「SSL 证书」在后，并把默认打开的页签从 SSL 换成 DDNS。其余页签（EasyTier 组网、NPS 内网穿透、备份与恢复）顺序不变。

## 0.3.8 — 2026-11-28

### 优化

- **公网地址 / 桥接端口改为默认收起**：这两项一般只在首次接入时设置一次，NPS 页签现在默认只显示一行摘要（`客户端连接地址 xxx · 桥接端口 yyy`），不再常驻两个输入框和「保存配置」按钮。
  - 需要调整时点摘要行右侧「修改」展开输入框，保存成功后自动收起回到摘要行；点「取消」直接放弃修改。
  - 摘要行带「（自动识别）」时表示地址跟随本机公网 IP；填写手动地址后该标注消失，填成与自动识别一致的值保存时仍按自动模式处理。

## 0.3.7 — 2026-11-28

### 新增

- **客户端在线 / 离线状态**：客户端列表每条会显示「● 在线 / ● 离线」，并附带来源 IP、客户端版本、当前连接数。
  - `clients.json` 里的 `IsConnect` 只是落盘时的快照，因此面板改为实时向 NPS 本机管理接口（`127.0.0.1:18080` 的 `/client/list`）取真实状态：后端缓存 + 15 秒轮询，界面每 15 秒自动刷新客户端状态，不打断其它操作。
  - 尚未取到实时数据时显示「检测中…」；NPS 停止或重启期间缓存失效，客户端重连后自动恢复。
  - 面板登录 NPS 管理接口复用会话 cookie，NPS 重启导致会话失效时会自动重新登录一次。

## 0.3.6 — 2026-11-27

### 新增

- **状态可设置（启用 / 停用）**：客户端列表与 TCP / UDP 隧道表格的「状态」列改成开关，点一下就直接切换启用 / 停用；单条编辑弹窗和客户端编辑弹窗也新增了「状态」下拉，可与其它字段一起保存。停用的记录保留在 NPS 配置里，但不会转发 / 不接受连接，随时可再启用。
- **隧道表显示客户端ID**：TCP / UDP 隧道表格新增「客户端ID」列（`#n`），「客户端」列单独显示备注名，对照备份文件或日志里的 `Client.Id` 更直接。

### 说明

- 状态切换沿用面板原有的写入流程：改 `clients.json` / `tasks.json` 后重启一次 NPS，客户端会在数秒内自动重连。

## 0.3.5 — 2026-11-27

### 改进

- **客户端显示 ID**：客户端列表每条都会显示 `ID n`，隧道表「客户端」列显示为「备注 #ID」，新建 / 编辑隧道的客户端下拉也带 `（#ID）`，编辑客户端弹窗标题同样带 ID，方便区分重名客户端、也方便对照备份文件里的记录。
- 客户端编辑保留了 vkey 重复校验，同名 vkey 无法保存，避免再次出现两条一样的连接命令。

## 0.3.4 — 2026-11-27

### 修复

- **NPS 隧道数据被清空后无法恢复**：`clients.json` / `tasks.json` 每次写入前都会自动留一份 `*.bak` 快照；容器启动时若发现记录文件为 0 字节而快照里还有数据，会自动用快照恢复再拉起 NPS。这样误删、异常重启导致的数据丢失可以直接找回。
- 删除客户端时的确认提示会写明「其名下 N 条隧道会被一起删除，且不可撤销」，避免误删整个客户端连带清空所有隧道。

## 0.3.3 — 2026-11-27

### 修复

- **刷新页面后 NPS 页签空白、一直显示「正在读取…」**：`loadNps()` 在前端缺失（只有调用没有定义），进入页签时直接抛异常，列表与配置全空，只有点「重启」才因为走另一条分支恢复。现已补上加载函数，并让加载失败时在状态行提示「读取失败」+ 原因，可点「刷新状态」重试。
- 进入 NPS 页签时每次都会重新拉取状态，不再因为一次失败就永久不刷新。

### 改进

- **配置回填**：保存配置、重启 / 停止、增删改客户端与隧道之后，公网地址与桥接端口输入框会回填当前实际值（此前一直停在占位提示，看着像没保存）。
- **隧道端口展示服务器地址**：监听地址为 `0.0.0.0` 的隧道不再原样显示 `0.0.0.0:端口`，而是显示服务器实际公网地址 + 端口，并用「全网卡」小标签标明它监听所有网卡；TCP / UDP / 其它隧道三张表都生效。
- 新建隧道弹窗的监听 IP 字段补上说明「0.0.0.0 表示全部网卡」。

## 0.3.2 — 2026-11-27

### 改进

- 面板新增「**其它隧道**」区块：从原生 NPS 迁移过来的 `socks5` / `httpProxy` 等非 TCP/UDP 记录不再被隐藏，可只读查看类型、端口、目标、客户端、备注、状态，并支持删除。此前这类记录在界面上完全不可见（数据本身不会丢，但容易误以为迁移失败）。
- 新增 / 编辑 / 删除隧道时始终基于完整的 `tasks.json` 记录集合读写，非 TCP/UDP 记录不会被覆盖或清空。

### 部署

- 服务器上原生（systemd）安装的 NPS 已停用并卸载，客户端与隧道数据迁入 `/console-data/nps/conf`，桥接端口沿用原生的 `9001`，现网客户端无需改配置；NPS 自带 Web 管理页不再对公网暴露（只在容器内监听 `127.0.0.1:18080`）。

## 0.3.1 — 2026-11-27

### 改进

- **NPS 公网地址自动识别**：「公网地址」不再需要手填，留空时后端自动读取本机公网 IP（优先读网卡上的公网地址，取不到再依次探测 `api.ipify.org` / `ifconfig.me` / `icanhazip.com`，3 秒超时），结果缓存在 `/console-data/nps/server-addr.txt`，重启后秒出；也可以用环境变量 `NPS_PUBLIC_ADDR`（或 `MEEKO_PUBLIC_ADDR`）固定覆盖。
- 面板配置区新增自动识别提示行：显示当前识别到的地址；输入框内容与自动识别值一致时按「空」保存，继续跟随本机地址变化。
- 输入框示例文案改为通用提示（「留空则自动使用本机公网 IP」），不再出现任何真实域名 / 公网 IP 示例，避免把具体部署信息写进界面和仓库。
- 客户端连接命令、`npc` 复制内容统一走「手动地址 → 自动识别地址」的取值顺序。

## 0.3.0 — 2026-11-27

### 新增

- **NPS 内网穿透服务端**集成进同一个容器：镜像内置 `nps 0.26.10`（按 `TARGETARCH` 从官方 release 下载 amd64/arm64 二进制），由后端在启动时拉起，数据落在 `/console-data/nps`。
- 面板新增「NPS 内网穿透」页签（位于「备份与恢复」之前），分三块管理：
  - **客户端**：添加 / 编辑 / 删除，自动生成 vkey，可一键复制 `npc -server=... -vkey=... -type=tcp` 连接命令。
  - **TCP 隧道** / **UDP 隧道**：单条添加、编辑、删除，并支持**批量添加**（每行 `端口 目标地址 备注`）、**批量编辑**（统一改客户端 / 监听 IP / 备注 / 密码 / 启用状态）、**批量删除**（勾选后一次删除）。
  - 支持修改桥接端口、面板显示公网地址，以及 NPS 进程的重启 / 停止 / 运行日志查看。
- 隧道改动后自动重启 NPS 使配置生效（先停进程、写数据文件、再拉起，避免运行中被覆盖）。

### 修改

- **备份与恢复**纳入 NPS 数据：`panel.json`、`conf/nps.conf`、`conf/clients.json`、`conf/tasks.json`、`conf/hosts.json` 都会随备份导出，恢复后自动重启 NPS。
- 镜像增加**服务端标识**：OCI 标签 `meeko.role=server`、`meeko.edition=server`，环境变量 `MEEKO_EDITION=server`，`/health` 返回 `edition`，面板标题旁显示「服务端版」徽标；GitHub Actions 的构建参数与标签同步加上该标识（`EDITION=server` / `NPS_VERSION`）。
- 启动日志文案由「SSL 证书管理服务」改为「Meeko 面板服务」。

### 说明

- NPS 自带的管理网页只监听 `127.0.0.1:18080`，不对外开放；镜像里也不再打包它的 Web 静态资源，界面统一走 Meeko 面板。
- 部署时需在防火墙/安全组放行 NPS 桥接端口（默认 `8024/tcp`）与各隧道端口（UDP 隧道同时放行 udp）。

## 0.2.4 — 2026-11-27

### 修改

- 浏览器标签页标题由「SSL 证书管理」改为「Meeko 面板管理」（`admin/index.html` 的 `<title>`），与页面主标题保持一致；SSL 证书仍是其中一个功能页签，不再是整站名称。

## 0.2.3 — 2026-11-27

### 修复

- 镜像导出改用 **skopeo**（`docker://` → `docker-archive:`），替代 `docker pull --platform` + `docker save`。
  原因：多架构镜像在 runner 的 containerd 镜像存储里只落单平台 manifest，`docker save` 会报
  `unable to create manifests file: NotFound: content digest sha256:…: not found`（arm64 导出因此失败，发行版被跳过）。
- 导出时显式写入 `<仓库>:<版本>` 引用，`manifest.json` 的 `RepoTags` 不再为空，`docker load` 后镜像直接带正确标签，无需手工 retag。
- 附带收益：不依赖 docker 守护进程，导出更稳、也不再重复拉取到本地镜像库。

## 0.2.2 — 2026-11-27

> 注：本版 CI 的导出步骤有缺陷（见 0.2.3），镜像虽已推送但发行版未生成，请直接使用 0.2.3。

### 新增

- **Release 附带镜像文件**：打 `v*` 标签后，CI 会把已推送的多架构镜像按平台导出成离线包，作为发行版资产上传：
  - `meeko-console-<版本>-linux-amd64.tar.gz`
  - `meeko-console-<版本>-linux-arm64.tar.gz`
  - `SHA256SUMS.txt`
- 新增 `export` job：按 `linux/amd64` / `linux/arm64` 矩阵并行 `docker pull` + `docker save`，产物经 artifact 传给发行 job，再 `gh release upload` 挂到对应 Release（`--clobber` 支持重复触发）。
- 离线部署路径：`docker load -i …tar.gz` 即可得到 `ghcr.io/cnmeeko/meeko-console:<版本>`，无需外网拉取。

## 0.2.1 — 2026-11-27

### 新增

- **自动发行版**：打 `v*` 标签后，构建成功的 Job 会接着创建 GitHub Release，正文自动生成——包含多架构说明、`docker pull` 命令（完整版本 + 主次版本）、镜像摘要、部署三行命令和 CHANGELOG 链接。
- Release 幂等：同一标签重复触发时改为更新说明，不会因「已存在」失败。

### 变更

- 工作流把镜像摘要（`digest`）从构建 Job 传给发行 Job，便于在发行说明里记录精确镜像。

## 0.2.0 — 2026-11-27

### 变更

- **网络模式改为 host**：`docker-compose.yml` 使用 `network_mode: host`，删除 `ports` 与 `extra_hosts`（host 模式下二者不兼容）。容器直接占用宿主 443 / 9443 / 11010–11012，EasyTier 的 TCP/UDP 监听不再经过 NAT。
- **修复 Caddy 抢占 80 端口**：`Caddyfile` 全局块新增 `auto_https disable_redirects`。宿主机已有 nginx 占用 80 时，Caddy 只监听 443/9443，证书继续走 TLS-ALPN。
- **管理接口收回到回环**：Caddy `admin` 从 `0.0.0.0:2019` 改为 `127.0.0.1:2019`；Node 新增 `HOST` 变量，默认只监听 `127.0.0.1:9600`，宿主机外部无法直连后端。
- **反代地址纠正**：`server.js` 不再把 `127.0.0.1` 改写成 `host.docker.internal`（host 模式下回环即宿主机），历史配置里的旧写法在启动时自动纠正为 `127.0.0.1`。
- **基础镜像可换源**：`Dockerfile` 的 `EASYTIER_IMAGE` / `CADDY_IMAGE` / `NODE_IMAGE` / `ALPINE_IMAGE` 均可通过 `--build-arg` 覆盖，构建末尾校验 node / caddy / easytier 版本。
- **部署脚本重写**：`deploy.sh` 增加 docker/compose 检查、`/dev/net/tun` 自动创建、端口占用检查、构建失败提示、启动后容器状态与 9443 探活，支持 `up` / `restart` / `logs`。
- **新增 `.env.example`**：账号密码与镜像源统一从 `.env` 读取；`.env` 已加入 `.gitignore` 与 `.dockerignore`。

### CI

- 工作流重写为版本驱动：读取 `VERSION`（tag 触发时以 tag 为准）生成 `0.2.0` / `0.2` / `latest` / `sha-xxxxxxx` 标签，同时写入 `org.opencontainers.image.version` 标签。
- 显式传入四个基础镜像的 build-arg，支持在仓库 **Variables** 中配置国内加速源。
- PR 只构建不推送；`workflow_dispatch` 可自定义构建平台；同一 ref 的重复构建自动取消。

## 0.1.0 — 2026-11-24

- 首个版本：Caddy 证书管理、DDNS（阿里云 / 腾讯云 / Cloudflare / Spaceship）、EasyTier 组网、备份与恢复、单容器多架构镜像。
