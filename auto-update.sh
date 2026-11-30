#!/usr/bin/env sh
# Meeko 面板 — 自动跟随 GHCR 最新镜像
#
# 配合 .github/workflows/easytier-watch.yml：
#   上游 easytier/easytier 内核更新 → CI 自动重建镜像（latest 标签）
#   → 本脚本每天拉取 latest，digest 变化就重建容器
#
# 安装：
#   chmod +x auto-update.sh
#   crontab -e  →  0 12 * * * /opt/jt808-ssl/auto-update.sh >> /var/log/meeko-autoupdate.log 2>&1
#
# 可用环境变量覆盖（写在 cron 行首或 /etc/default 里）：
#   MEEKO_IMAGE / MEEKO_CONTAINER / MEEKO_COMPOSE_DIR / MEEKO_SERVICE

set -u

IMAGE="${MEEKO_IMAGE:-ghcr.io/cnmeeko/meeko-console:latest}"
CONTAINER="${MEEKO_CONTAINER:-meeko-console}"
COMPOSE_DIR="${MEEKO_COMPOSE_DIR:-/opt/jt808-ssl}"
SERVICE="${MEEKO_SERVICE:-console}"
DOCKER="${DOCKER_BIN:-docker}"

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }

CUR="$($DOCKER inspect -f '{{.Image}}' "$CONTAINER" 2>/dev/null || true)"
if [ -z "$CUR" ]; then
  log "容器 $CONTAINER 不存在，退出"
  exit 1
fi

log "检查 $IMAGE"
if ! $DOCKER pull -q "$IMAGE" >/dev/null 2>&1; then
  log "pull 失败（网络问题或镜像不可用），保留当前版本"
  exit 2
fi

NEW="$($DOCKER inspect -f '{{.Id}}' "$IMAGE" 2>/dev/null || true)"
if [ "$NEW" = "$CUR" ]; then
  log "已是最新（${CUR#sha256:}），无需重建"
  exit 0
fi

log "发现新镜像：${CUR#sha256:} → ${NEW#sha256:}"
$DOCKER tag "$IMAGE" "meeko-console:latest" || { log "打 tag 失败"; exit 3; }

cd "$COMPOSE_DIR" || { log "目录不存在：$COMPOSE_DIR"; exit 3; }
if ! $DOCKER compose up -d --no-build --force-recreate "$SERVICE" >/dev/null 2>&1; then
  log "重建失败，请检查 docker compose 日志"
  exit 4
fi

sleep 10
if $DOCKER ps --filter "name=$CONTAINER" --format '{{.Status}}' | grep -q Up; then
  log "重建完成，当前内核：$($DOCKER exec "$CONTAINER" easytier-core --version 2>&1 | head -1)"
else
  log "警告：容器未处于运行状态，请立即手动检查"
fi
