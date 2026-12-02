#!/bin/sh
# Meeko 面板 —— 飞牛原生版启动器（不依赖 Docker）
# 由 cmd/main 后台调用：runner.sh <app_root> <data_root>
set -u

APP_ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
DATA_ROOT="${2:-/var/apps/meeko-console-client/shares/meeko-console-client}"

export PATH="$APP_ROOT/bin:$PATH"
export MEEKO_ROOT="$APP_ROOT"
export DATA_ROOT

mkdir -p "$DATA_ROOT/console-data" "$DATA_ROOT/caddy" "$DATA_ROOT/caddy-config" "$DATA_ROOT/run" "$DATA_ROOT/logs"
# 安装向导里填过的端口（ports.env），有就用，没有用默认值
[ -f "$DATA_ROOT/ports.env" ] && . "$DATA_ROOT/ports.env"

[ -f "$DATA_ROOT/domains.caddy" ] || printf '# 由 SSL 证书管理控制台自动生成，请勿手工修改\n' > "$DATA_ROOT/domains.caddy"

# Caddyfile 放数据目录，升级时不会被覆盖；首次从应用目录复制一份
[ -f "$DATA_ROOT/Caddyfile" ] || cp "$APP_ROOT/Caddyfile" "$DATA_ROOT/Caddyfile"

# Caddy 的证书/配置数据统一落在数据目录，卸载应用也不会丢证书
export XDG_DATA_HOME="$DATA_ROOT/caddy"
export XDG_CONFIG_HOME="$DATA_ROOT/caddy-config"

export CADDYFILE="$DATA_ROOT/Caddyfile"
export CADDY_SNIPPET="$DATA_ROOT/domains.caddy"
export CADDY_DATA="$DATA_ROOT/caddy"
export MEEKO_DOMAINS="$DATA_ROOT/domains.caddy"
export CADDY_BIN="$APP_ROOT/bin/caddy"
export MEEKO_PANEL_PORT="${MEEKO_PANEL_PORT:-9443}"
export MEEKO_HTTP_PORT="${MEEKO_HTTP_PORT:-8980}"
export MEEKO_HTTPS_PORT="${MEEKO_HTTPS_PORT:-8443}"
export MEEKO_CTRL_PORT="${MEEKO_CTRL_PORT:-8666}"
# 安装向导里填的本机对外 IP（留空则自动识别）
export MEEKO_LAN_IP="${MEEKO_LAN_IP:-}"

export PORT="${PORT:-9600}"
export HOST="${HOST:-127.0.0.1}"
export DATA_DIR="$DATA_ROOT/console-data"
export STATIC_DIR="$APP_ROOT/admin"
export DDNS_INTERVAL="${DDNS_INTERVAL:-300}"
export MEEKO_EDITION=client
# 版本号由 CI 在打包时替换占位符，面板顶部据此显示当前版本
export VERSION="${VERSION:-__MEEKO_VERSION__}"
export BACKUP_PREFIX="${BACKUP_PREFIX:-ssl-console-client-backup/}"
export NPC_BIN="$APP_ROOT/bin/npc"
export ET_CORE_BIN="$APP_ROOT/bin/easytier-core"
export ET_CLI_BIN="$APP_ROOT/bin/easytier-cli"
export ET_RPC_PORTAL=127.0.0.1:15888

CADDY_LOG="$DATA_ROOT/logs/caddy.log"

# 包里 node / caddy 以 .xz 存放（省一半体积），这里兜底再解一次，
# 正常情况 cmd/main 启动前已经解压好了
unpack_bins() {
    dir="$1"
    [ -d "$dir" ] || return 0
    for x in "$dir"/*.xz; do
        [ -f "$x" ] || continue
        out="${x%.xz}"
        [ -x "$out" ] && continue
        if command -v xz >/dev/null 2>&1; then
            xz -dc "$x" > "$out.tmp" 2>/dev/null || { rm -f "$out.tmp"; continue; }
        elif command -v xzcat >/dev/null 2>&1; then
            xzcat "$x" > "$out.tmp" 2>/dev/null || { rm -f "$out.tmp"; continue; }
        elif command -v busybox >/dev/null 2>&1 && busybox --list 2>/dev/null | grep -qx xzcat; then
            busybox xzcat "$x" > "$out.tmp" 2>/dev/null || { rm -f "$out.tmp"; continue; }
        else
            echo "[runner] 解压失败：系统缺少 xz 工具，无法展开 $x" >> "$CADDY_LOG" 2>&1
            continue
        fi
        mv "$out.tmp" "$out" && chmod +x "$out"
        echo "[runner] 已解压 $(basename "$out")" >> "$CADDY_LOG" 2>&1
    done
}
unpack_bins "$APP_ROOT/bin"

# node 定位：优先应用内置，其次系统自带的 node（部分情况下内置二进制不可执行）
if [ -x "$APP_ROOT/bin/node" ]; then
  NODE="$APP_ROOT/bin/node"
else
  NODE=$(command -v node 2>/dev/null)
fi
if [ -z "$NODE" ]; then
  echo "[runner] 找不到可执行的 node：$APP_ROOT/bin/node 不存在或不可执行" >>"$CADDY_LOG"
  exit 1
fi

"$CADDY_BIN" run --config "$CADDYFILE" --adapter caddyfile >>"$CADDY_LOG" 2>&1 &
echo $! > "$DATA_ROOT/run/caddy.pid"

# 等 Caddy 管理接口起来，最多 10 秒；失败也继续启动面板，面板里能看到 Caddy 日志
i=0
while [ $i -lt 10 ]; do
  if "$CADDY_BIN" reload --config "$CADDYFILE" --adapter caddyfile --address 127.0.0.1:2019 >/dev/null 2>&1; then
    echo "[runner] Caddy 已就绪"
    break
  fi
  i=$((i + 1))
  sleep 1
done

exec "$NODE" "$APP_ROOT/server/server.js"
