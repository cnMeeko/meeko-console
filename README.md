# Meeko 面板 — SSL 证书 + DDNS + EasyTier 一体化控制台

[![version](https://img.shields.io/github/v/tag/cnMeeko/meeko-console?label=version&color=blue)](https://github.com/cnMeeko/meeko-console/tags)
[![release](https://img.shields.io/github/v/release/cnMeeko/meeko-console?label=release&color=brightgreen)](https://github.com/cnMeeko/meeko-console/releases)
[![build](https://github.com/cnMeeko/meeko-console/actions/workflows/docker-build.yml/badge.svg)](https://github.com/cnMeeko/meeko-console/actions/workflows/docker-build.yml)

一个容器搞定 **SSL 证书自动签发/续期**、**DDNS 动态解析**、**EasyTier 组网**、**NPS 内网穿透**，全部在同一个 Web 控制台里配置。

基于 Caddy + Node.js + NPS，单镜像、单容器，开箱即用。当前版本 **0.3.6**（见 [`VERSION`](./VERSION)，变更记录见 [`CHANGELOG.md`](./CHANGELOG.md)）。

> 本镜像带 `meeko.role=server` / `meeko.edition=server` 标签，是**服务端版**（内置 NPS 服务端、EasyTier 服务端与 Caddy），面相部署在服务器上使用。用 `docker inspect` 可确认：

```bash
docker inspect ghcr.io/cnmeeko/meeko-console:latest \
  --format '{{ index .Config.Labels "meeko.role" }} / {{ index .Config.Labels "meeko.edition" }}'
```

---

## ✨ 功能特性

- **DDNS 动态解析**：内置支持阿里云、腾讯云、Cloudflare、Spaceship，可同时配置多个服务商，IPv4 / IPv6 分别管理。
- **SSL 证书管理**：Caddy 自动向 Let's Encrypt 申请并续期（90 天），支持为每个域名配置反向代理目标。
- **EasyTier 组网**：内置 EasyTier 节点/服务端，可配置多个初始节点、虚拟 IP（留空自动 DHCP）、14 个功能开关与端口转发；面板顶部与卡片内分别显示面板版本和当前 `easytier-core` 内核版本。
- **动态端口代理（自动转发）**：EasyTier 卡片一个开关（端口在安装向导里设，默认 8666），局域网里没装 EasyTier 的设备访问 `http://本机:8666/目标IP:端口` 就能临时穿透到对端子网，端口自动分配、5 分钟无流量自动释放，连接记录保留 7 天。
- **日志自动清理**：面板 / DDNS / NPS / EasyTier / 代理 / 备份的日志按天分文件，只保留最近 3 天。
- **NPS 内网穿透**：内置 NPS 服务端（0.26.x），客户端用 vkey 连上桥接端口后，把内网 TCP / UDP 服务映射到服务器；隧道支持批量添加、批量编辑、批量删除。
- **备份与恢复**：支持本地导入/导出配置，以及七牛云 Kodo 对象存储备份（含区域选择），NPS 的客户端与隧道数据一并备份。
- **零预置数据**：首次启动不含任何默认域名或 DDNS 记录，避免信息泄露。

---

## 🐳 快速开始（Docker Compose）

### 1. 准备目录与配置文件

创建项目目录，放入以下文件：

| 文件 | 说明 |
|------|------|
| `docker-compose.yml` | 见下方模板 |
| `Caddyfile` | Caddy 主配置（见仓库内 `Caddyfile`） |
| `domains.caddy` | 域名片段（由控制台自动生成，初始可为空文件） |

> `domains.caddy` 初始为空文件即可：`touch domains.caddy`

### 2. docker-compose.yml

```yaml
services:
  console:
    build:
      context: .
      args:
        EASYTIER_IMAGE: ${EASYTIER_IMAGE:-easytier/easytier:latest}
        CADDY_IMAGE: ${CADDY_IMAGE:-caddy:2.8-alpine}
        NODE_IMAGE: ${NODE_IMAGE:-node:20-alpine}
        ALPINE_IMAGE: ${ALPINE_IMAGE:-alpine:3.23}
    image: meeko-console:latest
    container_name: meeko-console
    restart: unless-stopped
    # 宿主机网络模式：不开端口映射，容器直接占用宿主 443 / 9443 / 11010-11012
    network_mode: host
    cap_add:
      - NET_ADMIN
      - NET_RAW
    devices:
      - /dev/net/tun:/dev/net/tun
    environment:
      TZ: Asia/Shanghai
      PORT: "9600"
      HOST: "127.0.0.1"
      CONSOLE_USER: ${CONSOLE_USER:-admin}
      CONSOLE_PASS: ${CONSOLE_PASS:-admin}
    volumes:
      - ./console-data:/console-data
      - ./data:/data
      - ./domains.caddy:/etc/caddy/domains.caddy
      - ./Caddyfile:/etc/caddy/Caddyfile:ro
    logging:
      driver: json-file
      options:
        max-size: "10m"
        max-file: "3"
```

### 3. 启动

```bash
# 推荐：一键脚本（含环境自检、端口检查、启动后自检）
./deploy.sh

# 或者手动
docker compose build console
docker compose up -d
```

### 4. 访问控制台

浏览器打开 `http://你的服务器IP:9443`，输入 `CONSOLE_USER` / `CONSOLE_PASS` 登录。

---

## 🏗️ 自行构建镜像

如果你想从源码构建（例如在国内服务器上使用镜像加速源）：

```bash
git clone 你的仓库地址
cd 仓库目录

# 国内可指定全部基础镜像的加速源（不传则用官方源）
docker build \
  --build-arg VERSION=$(cat VERSION) \
  --build-arg EASYTIER_IMAGE=m.daocloud.io/docker.io/easytier/easytier:latest \
  --build-arg CADDY_IMAGE=m.daocloud.io/docker.io/library/caddy:2.8-alpine \
  --build-arg NODE_IMAGE=m.daocloud.io/docker.io/library/node:20-alpine \
  --build-arg ALPINE_IMAGE=m.daocloud.io/docker.io/library/alpine:3.23 \
  -t meeko-console:latest .
```

---

## 🔧 配置说明

### 网络模式

容器使用 **host 网络模式**（`network_mode: host`），与宿主机共用网卡和回环地址：

- 不需要 `ports` 端口映射，Caddy 直接监听宿主机 443 / 9443，EasyTier 直接监听 11010–11012。
- 容器内的 `127.0.0.1` 就是宿主机本身，所以反代目标填 `127.0.0.1:8080` 可直接访问宿主机上的服务，不再需要 `host.docker.internal`。
- Node 后端只监听 `127.0.0.1:9600`，由容器内 Caddy 反代，宿主机外部无法直连 9600。
- Caddy 管理接口 `admin` 只监听 `127.0.0.1:2019`，避免暴露到公网。

### 端口

| 端口 | 协议 | 用途 |
|------|------|------|
| 443 | TCP/UDP | Caddy HTTPS（证书签发与域名反代） |
| 80 | TCP | 可选：勾选了「HTTP→HTTPS 重定向」的域名才会监听（可用 `http_port` 改成高位端口，见下） |
| 8980 | TCP | 可选：`Caddyfile` 里设置了 `http_port 8980` 时，Caddy 的 HTTP 跳转站点监听这里而非 80 |
| 9443 | TCP | 控制台 Web 入口（Caddy 反代到容器内 Node 9600） |
| 11010–11012 | TCP/UDP | EasyTier 组网监听端口 |
| 8024 | TCP | NPS 桥接端口（`npc` 客户端连接用） |
| 自定 | TCP/UDP | NPS 各隧道端口（TCP 隧道放行 tcp，UDP 隧道放行 udp） |
| 18080 | TCP | 仅回环：NPS 自带管理页（面板不靠它，不对外开放） |
| 9600 / 2019 | TCP | 仅回环：Node 后端与 Caddy 管理接口，不对外 |

> host 模式下这些端口直接占用宿主机端口，启动前需确认没有 nginx、caddy、面板等程序占用 443 / 9443。

### 环境变量

| 变量 | 默认值 | 说明 |
|------|--------|------|
| `CONSOLE_USER` | `admin` | 后台登录用户名 |
| `CONSOLE_PASS` | `admin` | 后台登录密码（**请务必修改**） |
| `DDNS_INTERVAL` | `300` | DDNS 检查间隔（秒） |
| `PORT` | `9600` | Node 监听端口 |
| `HOST` | `127.0.0.1` | Node 监听地址，默认仅回环 |
| `DATA_DIR` | `/console-data` | 控制台数据存储目录 |
| `CADDY_DATA` | `/data` | Caddy 证书存储目录 |
| `MEEKO_EDITION` | `server` | 镜像角色标识，服务端版为 `server` |
| `NPS_BIN` | `/opt/nps/nps` | NPS 服务端二进制路径 |
| `NPS_BRIDGE_PORT` | `8024` | NPS 桥接端口初始值（面板里可改，改完存 `panel.json`） |
| `NPS_WEB_PORT` | `18080` | NPS 自带管理页端口（只监听 127.0.0.1） |

> 可复制 `.env.example` 为 `.env` 填写账号密码与镜像源，Compose 会自动读取。

### 数据卷

| 宿主机路径 | 容器路径 | 说明 |
|------------|----------|------|
| `./console-data` | `/console-data` | 账号、域名、DDNS、EasyTier、NPS、备份配置 |
| `./data` | `/data` | Caddy 证书（迁移时务必保留，避免重复签发） |
| `./domains.caddy` | `/etc/caddy/domains.caddy` | 控制台生成的域名配置 |
| `./Caddyfile` | `/etc/caddy/Caddyfile` | Caddy 主配置（只读挂载） |

---

## 📖 使用指南

### 面板里的「使用说明」页

登录后页签最后一页是「使用说明」：首次登录、端口开放、SSL 证书、DDNS、EasyTier 组网、自动转发、NPS 客户端、备份与恢复、日志与记录，每项都写成可照做的步骤，不用再翻文档。

### 端口一览（防火墙需放行）

面板「使用说明」页（备份与恢复后面的页签）把这份清单和各功能的操作步骤一起列了出来。

| 端口 | 协议 | 用途 | 要求 |
| --- | --- | --- | --- |
| 9443 | TCP | 面板管理页 `http://设备IP:9443` | 必开 |
| 8443 | TCP | HTTPS 站点（域名反代 / 证书），想用 443 可在 Caddyfile 改 `https_port` | 必开 |
| 8980 | TCP | HTTP→HTTPS 跳转，仅勾选跳转后监听（可改 80） | 按需 |
| 11010、11011-11013 | TCP+UDP | EasyTier 组网监听，内核会派生相邻端口（wg/ws、quic/wss、faketcp） | 必开 |
| 8666 | TCP | 「自动转发」控制口，默认值在安装向导里设置 | 按需 |
| 40000-50000 | TCP | 「自动转发」临时隧道端口池 | 按需 |
| 15888 | TCP | EasyTier 状态 RPC，仅 `127.0.0.1` | 无需 |
| 9600 | TCP | 面板内部端口，仅 `127.0.0.1`，Caddy 反代 | 无需 |

出站方向：`80/443`（Let's Encrypt、DDNS、七牛 Kodo、NPS 客户端）、`11010` TCP+UDP 及以上（EasyTier 连接初始节点）。


### SSL 证书

在「SSL 证书」标签页添加域名，可填写反向代理目标（如 `127.0.0.1:8080`），留空则仅签发证书。保存后 Caddy 自动申请证书并生效。

反代地址下方可勾选「访问 HTTP 时重定向到 HTTPS（301）」：勾选后该域名额外生成一个监听 80 的站点，把 `http://域名` 301 跳到 `https://域名`，路径和查询串原样保留。

- 未勾选时不监听 80，沿用 `Caddyfile` 全局的 `auto_https disable_redirects`
- 勾选后 Caddy 需要监听一个 HTTP 端口；默认就是 80，**若宿主机 80 已被 nginx / 宝塔面板占用**，在 `Caddyfile` 全局块里设置 `http_port 8980`（仓库默认已带上），Caddy 改听 8980，重载就能成功，不会再报 `listen tcp :80: bind: address already in use`，容器重启也不会因为抢 80 而起不来
- 80 上的跳转此时由占用方执行：nginx 里写一个 `server { listen 80; server_name 域名列表; return 301 https://$host$request_uri; }`，或按下文的自动同步脚本维护
- 保存后同步重载 Caddy，错误信息直接在面板里显示，无需再去翻容器日志

**宿主机 80 被占用时的推荐做法**：面板只负责证书与 443 反代，80 的跳转交给 nginx，并且按面板域名自动同步——新增域名不用再手改 nginx：

- 脚本 `/root/meeko-redirect-sync.sh` 读 `console-data/domains.json`，生成 `/www/server/panel/vhost/nginx/meeko-http-redirect.conf`（`server_name` 就是面板里的全部域名），内容变化才 `nginx -t && reload`，失败自动回滚
- 加一条 cron：`* * * * * /root/meeko-redirect-sync.sh >/var/log/meeko-redirect-sync.log 2>&1`
- 效果：面板里加/删域名，一分钟内 80 的 301 列表自动跟上

### 动态端口代理（EasyTier「自动转发」）

EasyTier 卡片上只有一个开关：**自动转发**。开启后，本机多出一个控制端口 `8666`，局域网里没装 EasyTier 的裸设备（手机、电视、打印机、IoT）只要访问：

```
http://本机IP:8666/目标IP[:端口]
```

只写 IP 不写端口默认走 80（`/192.168.3.3` 等价于 `/192.168.3.3:80`），末尾多写一个 `/` 也会自动忽略。浏览器里打开这个地址会自动 302 跳转到类似 `http://本机IP:43224` 的临时地址并直接显示目标页面；用 curl / 脚本调用则返回 JSON（含 `proxy_url`），需要强制 JSON 可加 `?json=1`。前提是两端 EasyTier 都开了子网代理，并且本机能 `ping` / `curl` 到对端目标。

- 端口从 `40000-50000` 自动分配，默认 TTL 300 秒，最长 3600 秒（`?ttl=600` 可指定），到期自动关闭并释放端口
- 同一目标重复访问会复用已有隧道并顺延 TTL，不会把端口刷爆
- 其它协议一样能用：RDP `http://本机:8666/192.168.3.100:3389`，SSH `…/192.168.3.3:22`，拿返回的 `local_port` 去连
- 附加接口：`/list` 活跃隧道、`/close?port=48231` 手动关闭、`/check?target=IP:端口` 连通性预检、`/health` 健康检查
- 还会自动启动：开关状态存在 `proxy/config.json`，面板重启后按上次状态恢复

**改控制端口**：开关下方「控制端口」输入框填 `1024-65535` 之间的端口，点「保存」即可，立即生效并写入 `proxy/config.json`，重启后沿用。保存后面板会回读实际监听端口，显示「控制端口已改为 X」才算成功；若提示「端口未生效」，说明当前跑的还是旧版服务，去应用中心把面板停止再启动一次即可。切换端口不会断开已建立的隧道；若新端口被占用会提示失败并自动回滚到原端口，不会把服务搞挂。

**连接记录**：每次创建/复用都会记一条（目标、本地端口、时间、是否复用），写进 `proxy/records.jsonl`，只保留最近 **7 天**，超过 7 天的在启动时和每 6 小时自动删除；面板上只展示最近 12 条。

控制端口旁还有「自检」按钮：点一下会返回实际监听端口、本机连通性、面板识别到的本机 IP，并给出可用的局域网访问地址。控制端口旁边还有「测试转发」按钮：它会从局域网地址真的连一次隧道端口、向目标发一个 HTTP 请求，把结果分成「局域网连不上隧道端口（防火墙 / AP 隔离）」和「端口通了但目标没响应（EasyTier 子网代理没生效）」两种，比自检更接近真实访问。

若自检显示"正在监听 X、本机可连通"但手机访问不了，问题在防火墙 / AP 隔离 / 跨网段，不在面板。

端口池范围、TTL 这些默认值够用，所以界面上没有额外配置项；要改就编辑 `proxy/config.json` 后重启面板。

### 日志保留与自动清理

所有功能（面板自身、DDNS、NPS 客户端、EasyTier、动态端口代理、备份）的日志都按天落到 `<数据目录>/logs/<功能>-YYYY-MM-DD.log`，只保留最近 **3 天**：

- 启动时清一次，之后每 6 小时检查一次，超过 3 天的按文件名日期删除（老的无日期日志按修改时间判断）
- 飞牛版数据目录是 `/var/apps/meeko-console-client/shares/meeko-console-client/logs`，Docker 版是映射出来的 `console-data/logs`
- 想改保留天数：环境变量 `LOG_KEEP_DAYS`（默认 3）

### DDNS 动态解析

在「DDNS 动态解析」标签页点击「添加服务商」，选择服务商并填写密钥：

- **服务商**：阿里云 / 腾讯云 / Cloudflare / Spaceship
- **IPv4 / IPv6**：可分别填写公网 IP（留空自动获取）和域名列表
- 每行一个域名，如 `example.com`、`www.example.com`；可用 `主机记录:主域名` 格式手动指定
- Cloudflare 只需 API Token，Secret 留空

保存后立即执行一次，之后按 `DDNS_INTERVAL` 间隔自动检查。

### EasyTier 组网

在「EasyTier」标签页配置，基础设置只有 4 项：

- 网络名称、网络密码（必填）
- **初始节点（可添加多个）**：一行一个，协议可单独选（自动 / tcp / udp / ws / wss / quic / wg / ring / faketcp）。选「自动」或只填 `1.2.3.4:11010` 时按 tcp 连接（`easytier-core` 本身要求带协议前缀，面板会自动补）。
- 虚拟 IP（**留空即向服务端 DHCP 自动申请**，对应 `--dhcp true`；填了就固定用这个 IP）

主机名、监听地址（默认 `11010`，可多个，如 `11010, wg:11011`）放在「进阶参数」里，不改不用管。

卡片上方「已连接节点」会列出本机与当前所有对端：主机名、虚拟 IP、网段、延迟、丢包、隧道协议、上下行流量、对端内核版本，标签区分 **P2P / 中继 / 本机**；每 8 秒自动刷新，也可手动点「刷新」。这些数据来自安装包自带的 `easytier-cli`（读本机 `127.0.0.1:15888` 的 RPC），读不到只提示原因，不影响组网。卡片标题旁的小蓝标是当前 `easytier-core` 内核版本（如 `2.6.4-8428a89d`），顶部标题旁的小灰标是面板自身版本（如 `v0.3.24`），不要混淆。

点「高级设置」展开，功能开关全部是复选框，勾选才生效：

| 开关 | 对应参数 | 说明 |
| --- | --- | --- |
| 私有模式 | `--private-mode` | 只允许同一网络密钥的节点接入 |
| 不创建 TUN 设备 | `--no-tun` | 仅转发，走子网代理与端口转发 |
| 禁用 P2P | `--disable-p2p` | 强制走中继，适合打洞不通的网络 |
| 延迟优先 | `--latency-first` | 优先最低延迟路径而非最短跳数 |
| 多线程运行时 | `--multi-thread` | 多核转发，吞吐更高 |
| QUIC 代理 TCP | `--enable-quic-proxy` | 丢包网络下提升吞吐，需两端都开 |
| KCP 代理 TCP | `--enable-kcp-proxy` | UDP 丢包严重时更稳 |
| 关闭加密 | `--disable-encryption` | 两端必须一致，省 CPU，不建议公网 |
| 不使用 IPv6 | `--disable-ipv6` | 只跑纯 IPv4 |
| 禁用 UPnP 自动映射 | `--disable-upnp` | 不让内核自动开端口 |
| 子网代理走系统内核 | `--proxy-forward-by-system` | 内核转发替代内置 NAT |
| 不监听端口 | `--no-listener` | 只主动连初始节点 |
| 允许作为出口节点 | `--enable-exit-node` | 其他节点可把流量走本机 |
| 魔法 DNS | `--accept-dns` | 可用 `hostname.et.net` 访问节点，会改系统 DNS |

**端口转发**（勾选「启用端口转发」后填表，一行一条，可多条）：

```
udp://0.0.0.0:12345/10.126.126.1:23456
tcp://0.0.0.0:8080/10.126.126.1:80
```

格式是 `协议://监听地址:端口/目标虚拟地址:端口`，走 `--port-forward`。

**进阶参数**：子网代理（`--proxy-networks`，如 `192.168.1.0/24`）、出口节点（`--exit-nodes`）、SOCKS5 端口（`--socks5`）、MTU（`--mtu`）、压缩（`--compression none|zstd`）、连节点默认协议（`--default-protocol`）。

点「保存并启动」即可。

**为什么以前会「自己停止」**：面板把 `easytier-core` 当子进程跑，面板被升级/重启时子进程可能残留，继续占着 11010 与 rpc 门户 15888；新进程起来 bind 失败立刻退出，表现就是一直「已停止」。0.3.25 起：

- 启动前先按 pid 文件（`console-data/easytier/core.pid`）清掉残留进程，Linux 上再扫 `/proc` 兜底找出走同一 rpc 门户的旧 `easytier-core`
- rpc 门户被别的进程占着时，自动从 15888 往后挑一个能绑的端口
- 内核意外退出按 3/5/10/20/30 秒退避自动重启，跑满 60 秒重置计数；面板会显示「已停止 · 上次退出 code=… · 正在自动重启」
- 飞牛的 `cmd/main stop`、`upgrade_init`、`uninstall_init` 都会连带清掉 `easytier-core` 与 `npc`，不再留下占端口的孤儿进程

启动前还会按 `/proc/net` 查「谁在监听配置里的端口」，如果是自己的残留内核就清掉；如果是别的程序（最常见是以前 Docker 版留下的 `docker-proxy`），面板会直接显示「端口 11010 被 pid N（进程名）占用」，旧 Docker 容器请先 `docker ps` 找到它再 `docker rm -f`，或者到「进阶参数」把监听端口改成 11011 之类没被占的。连续 6 次启动即退出后会自动暂停重启，不再刷屏。

### NPS 内网穿透

「NPS 内网穿透」标签页分三块：

1. **服务端状态**：显示 NPS 进程、桥接端口、运行日志；**公网地址留空时自动读取本机公网 IP**（先取网卡地址，取不到再用外网探测，结果缓存在 `console-data/nps/server-addr.txt`），也可填成已解析到该地址的域名；桥接端口默认 `8024`，支持重启 / 停止。需要固定覆盖时设环境变量 `NPS_PUBLIC_ADDR`。
2. **客户端**：添加时自动生成 vkey，列表显示 `ID n` 和**在线 / 离线**（实时取自 NPS 本机管理接口，每 15 秒自动刷新，另附来源 IP、客户端版本、当前连接数）；每条客户端都能一键复制连接命令，也能直接启停（停用后该客户端连不上桥接端口）：

```bash
npc -server=你的公网地址:8024 -vkey=xxxxxx -type=tcp
```

3. **TCP 隧道 / UDP 隧道**：把服务器端口映射到客户端内网地址（`目标地址` 填 `127.0.0.1:22` 这类**客户端侧**地址）。支持：
   - 单条添加 / 编辑 / 删除；
   - **批量添加**：每行 `端口 目标地址 备注`，例如：

     ```
     9001 127.0.0.1:22 内网 SSH
     9002 192.168.1.10:3306 数据库
     ```

   - **批量编辑**：勾选多条后统一改客户端、监听 IP、备注、访问密码、启用状态（留空的项保持不变）；
   - **批量删除**：勾选后一次删除；
   - **状态可设置**：表格「状态」列是开关，点一下直接启用 / 停用；表格里的「客户端ID」列显示当前隧道归属的客户端编号，方便与备份文件对照。停用的隧道保留配置但不转发。

改动保存后面板会自动重启 NPS 进程使配置生效（隧道会短暂中断数秒）。别忘了在防火墙 / 安全组放行桥接端口与各隧道端口。

> 数据安全：每次写入 `clients.json` / `tasks.json` 前都会留一份同目录的 `*.bak` 快照；如果记录文件被清成 0 字节（误删、异常重启等），容器启动时会自动用快照恢复。删除客户端会连带删除其名下所有隧道，确认框会提示条数。

4. **其它隧道**：`tasks.json` 里如果存在 `socks5` / `httpProxy` 等非 TCP/UDP 记录（典型场景是从原生安装的 NPS 迁移过来），面板会在「其它隧道」区块里只读展示并可删除，避免这些记录在界面上"消失"。要新建或编辑这类隧道，请在 NPS 原生方式里改，或继续使用 TCP/UDP。

> 从原生 NPS 迁移：停掉原生进程（`systemctl disable --now Nps`），把 `conf/clients.json`、`conf/tasks.json`、`conf/hosts.json` 拷到 `console-data/nps/conf/`，桥接端口保持与原一致（现网客户端无需改配置），再重启容器即可。

### 备份与恢复

在「备份与恢复」标签页：
- **本地**：导出配置为 `.tar.gz`，或上传备份包恢复
- **七牛云**：配置 AccessKey / SecretKey / Bucket / 存储区域 / 下载域名后，可上传备份到对象存储并随时恢复

备份内容包含账号、域名、DDNS、EasyTier，以及 NPS 的 `panel.json` / `conf/nps.conf` / `conf/clients.json` / `conf/tasks.json` / `conf/hosts.json`；恢复后 NPS 会自动重启加载新数据。

---

## 🤖 GitHub Actions 自动构建

仓库内置 `.github/workflows/docker-build.yml`，推送代码到 `main` 分支或打 `v*` 标签时，会自动构建多架构（`linux/amd64`、`linux/arm64`）镜像并推送到 **GHCR**（GitHub Container Registry）。

镜像地址格式：

```
ghcr.io/cnmeeko/meeko-console:latest
```

标签由 CI 按 `VERSION` 文件自动生成，同一个版本号会同时产出四类标签：

构建流水线还会写入服务端标识：构建参数 `EDITION=server`、`NPS_VERSION=<版本>`，镜像标签 `meeko.role=server` / `meeko.edition=server`，所以从 GHCR 拉下来的都是服务端版。

| 标签 | 示例 | 说明 |
|------|------|------|
| 完整版本 | `0.2.1` | 与 `VERSION` / git tag 一致 |
| 主次版本 | `0.2` | 便于只跟随次版本更新 |
| `latest` | `latest` | 仅默认分支（main）构建时生成 |
| 提交号 | `sha-1a2b3c4` | 便于回溯到具体提交 |

> 打 `v*` 标签触发时，以标签号作为版本，`VERSION` 文件仅作为普通分支构建的版本来源。

### 发版流程

1. 改 `VERSION`（如 `0.3.0`）并更新 `CHANGELOG.md`；
2. 提交并推送到 `main`；
3. 打标签：`git tag v0.3.0 && git push origin v0.3.0`。

推送标签后 CI 会做三件事：**构建多架构镜像并打上 `0.3.0` / `0.3` / `sha-…` 标签**，**把镜像按平台导出成离线包**，再**自动创建 GitHub Release（发行版）**并把离线包作为附件挂上去 —— 所以「发行版」页面始终显示当前最新版本，而且能直接下载到该版本的镜像文件，不用手工点「Draft a new release」。重复推送同一标签时会更新说明并覆盖同名附件。

发行版附件（Assets）：

| 文件 | 说明 |
|------|------|
| `meeko-console_<版本>_DOCKERamd64.tar.gz` | x86_64 服务器用的镜像离线包（`docker save` 产物） |
| `meeko-console_<版本>_DOCKERarm64.tar.gz` | ARM64 服务器用（甲骨文 ARM、群晖 ARM 机型等） |
| `SHA256SUMS.txt` | 两个包的 sha256，下载后校验 |

内网 / 无外网服务器这样部署，不连 GHCR 也能跑：

```bash
docker load -i meeko-console_0.3.44_DOCKERamd64.tar.gz   # 按服务器架构选
sha256sum -c SHA256SUMS.txt
# 加载后镜像标签为 ghcr.io/cnmeeko/meeko-console:0.3.0
docker tag ghcr.io/cnmeeko/meeko-console:0.3.0 meeko-console:latest
```

再把 `docker-compose.yml` 里的 `build:` 段删掉、保留 `image: meeko-console:latest`，`bash deploy.sh up` 就直接用它启动。


首次使用需在仓库 **Settings → Actions → General → Workflow permissions** 中勾选 **Read and write permissions**，并在 **Packages** 设置中将镜像可见性设为 Public 或按需授权。

国内构建可选的加速源，在仓库 **Settings → Secrets and variables → Actions → Variables** 里新增（不配置则用官方源）：

| 变量名 | 示例值 |
|--------|--------|
| `EASYTIER_IMAGE` | `m.daocloud.io/docker.io/easytier/easytier:latest` |
| `CADDY_IMAGE` | `m.daocloud.io/docker.io/library/caddy:2.8-alpine` |
| `NODE_IMAGE` | `m.daocloud.io/docker.io/library/node:20-alpine` |
| `ALPINE_IMAGE` | `m.daocloud.io/docker.io/library/alpine:3.23` |
| `NPS_VERSION` | `0.26.10`（NPS 服务端版本，默认即此值） |

### EasyTier 内核自动跟随

镜像里的 `easytier-core` 二进制取自上游 `easytier/easytier` 官方镜像。仓库内置 `.github/workflows/easytier-watch.yml`，每天北京时间 11:17 检查一次上游 `latest` 的镜像 digest：

- **digest 变了**（上游真的换了内核）→ 更新基线文件 `.github/easytier-baseline` → 提交 → 主动触发 `docker-build.yml` 重建镜像，`0.3.15` / `0.3` / `latest` / `sha-…` 全部刷新到新内核
- **digest 没变** → 什么都不做，不浪费 Actions 额度

基线值会被 `docker-build.yml` 解析成 `FROM easytier/easytier@sha256:…` 钉进构建，保证同一版本镜像可复现；如果仓库 Variables 里配置了 `EASYTIER_IMAGE`（例如国内加速源），则以变量优先。

想立刻手动同步一次：**Actions → 跟随 EasyTier 内核更新 → Run workflow**。

服务器侧跟进（镜像重建之后）：

```bash
# 用 GHCR 镜像部署的机器
docker compose pull && docker compose up -d

# 本地构建的机器
bash deploy.sh up
```

### 服务器自动跟随（可选）

仓库根目录的 `auto-update.sh` 可以把「拉新镜像 + 重建容器」也交给服务器自己完成，配合上面的内核跟随，形成完整闭环：上游换内核 → CI 重建镜像 → 服务器次日自动更新容器。

```bash
# 放到面板目录，装到 cron（每天 12:17，比 CI 的 11:17 晚一小时）
cd /opt/jt808-ssl
chmod +x auto-update.sh
echo '17 12 * * * root /opt/jt808-ssl/auto-update.sh >> /var/log/meeko-autoupdate.log 2>&1' > /etc/cron.d/meeko-autoupdate
chmod 644 /etc/cron.d/meeko-autoupdate

# 先手动跑一次验证
/opt/jt808-ssl/auto-update.sh
```

脚本只会比较 `ghcr.io/cnmeeko/meeko-console:latest` 与当前运行容器的镜像 ID，一致就直接退出（不重建、不中断面板）；不一致才 `docker tag` + `docker compose up -d --no-build --force-recreate console`，并把重建后容器的 `easytier-core --version` 写进日志。容器名/服务名/目录不同时用 `MEEKO_CONTAINER`、`MEEKO_SERVICE`、`MEEKO_COMPOSE_DIR` 覆盖。

面板「EasyTier 服务端」卡片标题右侧会显示当前跑着的内核版本（例如 `2.6.4-8428a89d`），可以和 `docker exec meeko-console easytier-core --version` 对照确认是否已更新到位。

---

## 📦 飞牛 fnOS 原生应用（FPK）

`FN/` 是飞牛 fnOS 的**原生应用**工程，产物 `.fpk`，**不需要 Docker**：包内自带 node 运行时、Caddy、`easytier-core` 与 `npc` 客户端，由 `cmd/main` 直接在宿主机拉起进程。面板 9443、HTTPS 站点 8443（飞牛自己占用 443）、七牛备份前缀 `ssl-console-client-backup/`、NPS 走客户端模式。

应用显示名就是「Meeko 面板」，**不带版本号后缀**；版本号只作为应用元数据（应用中心里的版本标记），只有 Release 文件名才带版本。

### 安装（手动上传）

1. 到 [Releases](https://github.com/cnMeeko/meeko-console/releases) 下载对应架构：`meeko-console-client_<版本>_FNOSx86.fpk` 或 `_FNOSarm.fpk`
2. 飞牛「应用中心 → 手动安装」，上传后按向导装完
3. 桌面出现「Meeko 面板」图标，点开是窗口化界面；也可以直接访问 `http://NAS_IP:9443`
4. 默认账号 `admin / admin`，登录后立刻在「修改账号」里改掉

开了「自动转发」会额外监听控制端口（默认 `8666`，安装向导里可设）和 `40000-50000`（临时隧道端口），飞牛若开了防火墙需放行这两个范围（限内网来源）；改了控制端口记得同步放行新端口。

数据在飞牛共享目录 `meeko-console-client/` 下：`console-data`（账号/域名/EasyTier/NPS/备份配置）、`caddy`（证书与 Caddy 数据）、`domains.caddy`（反代片段）、`logs`。升级、重装都会自动接回。

### 包体积与首次解压

包内 `node` 与 `caddy` 以 `.xz` 存放（`bin/node.xz`、`bin/caddy.xz`），安装包里不含这两个未压缩的 120MB / 51MB 大文件，所以 fpk 从 76MB 降到约 54MB。安装完成时 `cmd/install_callback` 会就地展开成 `bin/node`、`bin/caddy` 并加执行权限；如果安装阶段没跑到，`cmd/main start` 和 `runner.sh` 启动前还会再兜底解压一次。解压需要系统的 `xz`（飞牛自带的 Debian 基础环境里都有，缺失时退到 `xzcat` / `busybox xzcat`，仍不可用会把原因写进安装日志和 `logs/meeko.log`）。

### 加到 FnDepot / Moo 应用源

仓库根目录同时提供两套源索引，推 `v*` tag 后由 Action 自动写入新版本号、sha256 与包大小：

| 商店 | 粘贴这个地址 | 说明 |
|---|---|---|
| FnDepot | `https://github.com/cnMeeko/meeko-console` | 读取仓库根 `fnpack.json`（V2 格式，也支持填它的 JSON 直链） |
| Moo | `https://github.com/cnMeeko/meeko-console` | 首页搜索框可直接粘贴，也支持 `https://raw.githubusercontent.com/cnMeeko/meeko-console/main/moo.json` |
| 通用 JSON 直链 | `https://raw.githubusercontent.com/cnMeeko/meeko-console/main/fnpack.json` | 任何支持外部源的客户端都能加 |

- FnDepot：`应用源管理 → 添加源`，粘贴仓库地址
- Moo：`设置 → 应用源设置 → 添加应用源`，或首页搜索框粘贴

加完后在商店里搜「Meeko 面板」，会按设备架构自动选 x86 / arm 包，卡片上显示当前版本，可直接安装或更新。

### 端口与证书

| 用途 | 端口 | 说明 |
|---|---|---|
| 面板 | 9443 | 飞牛桌面入口、手机浏览器都走这个 |
| HTTPS 站点（反代域名） | 8443 | 环境变量 `MEEKO_HTTPS_PORT` 控制，默认避开被 fnOS 占用的 443 |
| EasyTier | 11010-11012 | 组网监听，UDP/TCP 都要放行 |
| NPS 客户端 | 出站 | 不需要入站端口，主动连服务端 8024 |

证书这块要说清楚：Caddy 走 Let's Encrypt 的 **TLS-ALPN-01** 验证，Let's Encrypt 固定连 `443`。飞牛的 nginx 已经占了 443，所以在 NAS 上直接签会被挡。三个可选做法：

- 路由器上把 **外网 443 → NAS 的 8443** 做端口转发，域名 A 记录指向公网 IP，签证书就能通过（推荐，不用动飞牛自带的 web）
- 或者用「已有证书上传 / 手动配置」的方式，把别处签好的证书放进来
- 局域网自用的话，不签公网证书、只在面板里配反代也完全能用

### NPS 客户端

客户端版没有内置 NPS 服务端，走的是 `npc`：

1. 在远端 NPS 服务端的「客户端」页面新建客户端，拿到 `vkey`
2. 面板 →「NPS 客户端」→ 填服务端地址（如 `1.2.3.4:8024`）+ `vkey` + 连接方式（默认 tcp，TLS 用 wss，UDP 加速用 kcp）
3. 点「保存并启动」，日志区会显示连上与否；隧道在服务端的「TCP/UDP 隧道」里配

### 备份前缀

客户端版默认把七牛云备份放在 `ssl-console-client-backup/`，与服务端版的 `ssl-console-backup/` 分开。要改就在面板「备份」页改前缀，或用环境变量 `BACKUP_PREFIX` 指定默认值。

### 运行与排障

原生版是宿主机上的普通进程（Node + Caddy），不是容器：

```bash
# 看进程
ps aux | grep -E "meeko-console-client/target|bin/caddy"

# 面板日志 / Caddy 日志
tail -f /var/apps/meeko-console-client/shares/meeko-console-client/logs/meeko.log
tail -f /var/apps/meeko-console-client/shares/meeko-console-client/logs/caddy.log

# 手动启停（飞牛的开关同样调它）
/bin/sh /var/apps/meeko-console-client/target/cmd/main start
/bin/sh /var/apps/meeko-console-client/target/cmd/main stop
/bin/sh /var/apps/meeko-console-client/target/cmd/main status
```

`cmd/main status` 返回 0 表示运行中、3 表示未运行，飞牛应用中心就是按这个判断健康的。改了数据目录里的 `Caddyfile` 后，用面板里任意保存动作触发 reload，或重启面板。

### 自己打包

CI 会把二进制按架构下载后塞进 `app/bin`，本地打包要自己准备这四样：`node`（22.x）、`caddy`、`easytier-core`、`npc`，放进 `FN/app/bin/` 后再执行：

```bash
# 下载 fnpack（Linux/macOS/Windows 都有）
curl -fsSL -o fnpack https://static2.fnnas.com/fnpack/fnpack-1.3.3-linux-amd64 && chmod +x fnpack

cp -r server FN/app/server && cp -r admin FN/app/admin
chmod +x FN/cmd/* FN/app/runner.sh FN/app/bin/*

# 打 x86
sed -i 's/^platform *=.*/platform              = x86/' FN/manifest
./fnpack build --directory FN --nosign

# 打 arm（换一份 arm 架构的二进制再打，manifest 里的 platform 改成 arm）
```

`fnpack build` 不带证书时用 `--nosign`，产物可以手动安装（飞牛会提示未签名）。要正式分发就去飞牛开放平台申请开发者证书，然后 `fnpack cert import -key developer.key -crt developer.crt`，之后去掉 `--nosign`。

CI 里已自动化：`.github/workflows/fnos-fpk.yml` 按 matrix 拉取对应架构的 node / caddy / easytier / npc，校验二进制架构后打包，推 `v*` tag 时上传 Release 并回写 `fnpack.json` / `moo.json`。

---

## 🧩 OpenWrt / iStoreOS（IPK）

`OWRT/` 是 OpenWrt 侧的服务包工程，产物 `.ipk`，x86 与 arm 各一份。OpenWrt 是 musl 环境，跑不了飞牛那套 glibc 原生二进制，所以 IPK 用 **Docker 容器**（host 网络）跑同一个镜像，ipk 本身只负责装服务脚本，包内没有架构相关文件（arm 包的 `Architecture` 写 `all`，兼容 `aarch64_cortex-a53` / `aarch64_cortex-a72` / `armv7` 等各种 opkg 架构命名）。

### 安装

> 「自动转发」开了以后，路由器会额外监听控制端口（默认 `8666`，安装向导可改）与 `40000-50000`。容器是 host 网络，端口直接绑在路由上；OpenWrt 默认 LAN 区 input 是放行的，如果改成了拒绝，加一条：`uci add firewall rule` 或直接在 LuCI「网络 → 防火墙 → 通信规则」里放行 TCP `8666`（或你改后的端口）与 `40000-50000`（来源限 LAN）。

前提：设备上已装好 Docker（iStoreOS 在「iStore 应用商店 → Docker」里一键装）。

```bash
# x86 设备
# OpenWrt / iStoreOS（opkg，含 24.10 内核 6.x）
opkg install meeko-console_<版本>_OWRTx86.ipk

# arm 设备（通用包）
opkg install meeko-console_<版本>_OWRTarm.ipk

# 若 opkg 仍报架构不符
opkg install --force-architecture meeko-console_<版本>_OWRTarm.ipk

OpenWrt 25.x（内核 6.6 起，包管理换成 apk）用 `.apk`（未签名，需 `--allow-untrusted`）：

apk add --allow-untrusted ./meeko-console_<版本>_OWRTx86.apk
apk add --allow-untrusted ./meeko-console_<版本>_OWRTarm.apk

# 安装后启动/自启
/etc/init.d/meeko-console enable
/etc/init.d/meeko-console start
```

管理页 `http://设备IP:9443`，默认 `admin / admin`。

### 文件与配置

| 路径 | 用途 |
|---|---|
| `/etc/init.d/meeko-console` | 启停脚本（start / stop / restart / status） |
| `/etc/meeko-console/meeko.env` | 镜像地址、面板端口、HTTPS 端口、备份前缀、附加 docker 参数 |
| `/etc/meeko-console/data/` | 持久数据：`console-data`、`caddy`、`domains.caddy` |

改完 `meeko.env` 执行 `/etc/init.d/meeko-console restart` 生效；容器日志用 `docker logs -f meeko-console`。

路由器上的 80/443 通常被 uhttpd 占用，所以 HTTPS 站点默认走 8443；要签 Let's Encrypt 就把外网 80/443 转发到设备的 443/8443，或在面板「SSL 证书」页直接上传证书。EasyTier 需要内核带 tun 模块（`/dev/net/tun`），没有的话该功能不可用，其余功能正常。

## 🩺 常见部署错误

| 现象 | 原因 | 处理 |
|------|------|------|
| `error gathering device information while adding custom device "/dev/net/tun": no such file or directory` | 服务器未启用 TUN/TAP（OpenVZ / LXC 常见） | `modprobe tun`；仍无 `/dev/net/tun` 则需服务商开启或换 KVM/物理机，EasyTier 必须有 TUN |
| `Bind for 0.0.0.0:443 failed: port is already allocated` 或 Caddy 日志 `address already in use` | 宿主机已有 nginx / caddy / 宝塔面板占用 443 或 9443 | 停掉占用服务；host 模式下无法改映射端口 |
| `network_mode: host` 与 `ports` 同时存在 → `conflicting options: port publishing and the container type network mode` | 旧版 compose 文件残留 `ports` | 已在本仓库移除，host 模式下不要再写 `ports` |
| 构建阶段拉取 `caddy` / `node` / `easytier` 镜像超时 | 国内访问 Docker Hub 受限 | 用 `CADDY_IMAGE` / `NODE_IMAGE` / `ALPINE_IMAGE` / `EASYTIER_IMAGE` 换加速源，或配置 `registry-mirrors` |
| `docker: 'compose' is not a docker command` | 只装了旧版 docker-compose 或未装 compose 插件 | 安装 `docker-compose-plugin`，`deploy.sh` 会自动兼容 v1 |
| 证书一直 pending，Caddy 日志报 DNS / 连接失败 | 域名未解析到本机、80/443 被防火墙拦截、或 DNS 有 CDN 代理 | 确认 A 记录指向本机公网 IP，放行 443，Cloudflare 记录设为 DNS-only |
| Caddy 日志 `listen tcp :80: bind: address already in use` | 宿主机上 nginx / 宝塔面板等已占用 80。全局已加 `auto_https disable_redirects`（本仓库默认已加），只有手动勾选了「HTTP→HTTPS 重定向」的域名才会监听 80 | 未勾选跳转时不监听 80，证书走 TLS-ALPN；确实需要跳转就先停掉占用 80 的程序，或在 nginx 上自行配置跳转 |
| 反代到宿主机服务 502 | 目标服务只监听 `127.0.0.1` 之外的地址或端口不对 | host 模式下直接填 `127.0.0.1:端口` 即可，无需 `host.docker.internal` |

迁移提示：从桥接模式切换到 host 模式后，历史配置里如果存过 `host.docker.internal`，启动时会被自动纠正为 `127.0.0.1`，无需手工改 `domains.caddy`。

### 忘记后台账号密码

账号存在 `console-data/account.json`，只保存加盐哈希，无法找回原密码，只能重设。登录页的「忘记账号密码？」弹窗会给出同样的指令，在服务器终端执行即可——执行后账号和密码都会变成 `admin`（小写）：

```bash
docker exec meeko-console node -e "const c=require('crypto'),f=require('fs'),u='admin',p='admin',s=c.randomBytes(16).toString('hex');f.writeFileSync('/console-data/account.json',JSON.stringify({username:u,salt:s,hash:c.scryptSync(p,s,64).toString('hex')},null,2));console.log('账号密码已重置为 admin / admin')"
```

改完立即生效、无需重启容器，登录后到「修改账号」改成自己的密码。容器名不是 `meeko-console` 时用 `docker ps` 查实际名称；compose 部署可改用 `docker compose exec console node -e "..."`（在面板目录执行）。也可以直接删掉 `console-data/account.json` 后重启容器，账号密码会回到 `CONSOLE_USER` / `CONSOLE_PASS` 的初始值。

---

## ⚠️ 安全提示

- **务必修改默认密码** `CONSOLE_PASS`，切勿使用默认的 `admin`。
- 服务器凭据、AccessKey 等敏感信息请勿提交到代码仓库（例如 `服务器登录信息.md`）。
- 控制台建议仅在内网或通过 VPN 访问，或在 Caddy 中为 9443 配置访问控制。
- host 网络模式下容器直接占用宿主端口，`2019`（Caddy 管理接口）与 `9600`（Node 后端）已限定为仅回环访问。

---

## 📄 许可证

MIT
