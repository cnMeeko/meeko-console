#!/bin/bash
# 打 OpenWrt 25.x（apk-tools 3）用的 .apk（v2 结构，未签名，安装需 --allow-untrusted）
# 用法: scripts/make-apk.sh <arch> <suffix> [outdir]
set -euo pipefail
VER=$(tr -d '[:space:]' < VERSION)
ARCH=${1:-x86_64}
SUFFIX=${2:-x86}
OUT=${3:-dist-apk}

rm -rf build-apk && mkdir -p build-apk
cp -r OWRT/data/. build-apk/
cp OWRT/control/postinst build-apk/.post-install
cp OWRT/control/prerm build-apk/.pre-deinstall
chmod +x build-apk/.post-install build-apk/.pre-deinstall build-apk/etc/init.d/meeko-console
SIZE=$(du -sb build-apk | cut -f1 | tr -d ' ')
cat > build-apk/.PKGINFO <<EOF
pkgname = meeko-console
pkgver = ${VER}-r0
pkgdesc = Meeko panel: SSL cert + DDNS + EasyTier + NPS client console (Docker host network, port 9443)
url = https://github.com/cnMeeko/meeko-console
arch = ${ARCH}
size = ${SIZE}
origin = meeko-console
maintainer = cnMeeko <cmd086@126.com>
builddate = $(date +%s)
license = MIT
EOF
mkdir -p "$OUT"
ENTRIES=$(cd build-apk && ls -A)
tar --owner=0 --group=0 --numeric-owner -czf "$OUT/meeko-console_${VER}_OWRT${SUFFIX}.apk" -C build-apk $ENTRIES
ls -l "$OUT/meeko-console_${VER}_OWRT${SUFFIX}.apk"
