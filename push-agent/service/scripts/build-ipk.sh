#!/bin/bash
# Сборка homed-service-push под OpenWrt-архитектуру и упаковка ipk.
# Запуск: scripts/build-ipk.sh                (ARCH=arm_cortex-a7_neon-vfpv4 по умолчанию)
#         ARCH=aarch64_generic scripts/build-ipk.sh
# Тулчейны ожидаются в $TC (~/tc): gcc-<ARCH>-openwrt-linux-* и qt-<ARCH>-openwrt-linux-*.
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TC="${TC:-$HOME/tc}"
NAME=homed-push
PKGNAME=homed-service-push
VERSION=1.0.2
ARCH="${ARCH:-arm_cortex-a7_neon-vfpv4}"
PKG="${PKGNAME}_${VERSION}_${ARCH}.ipk"

GCC_DIR="$(ls -d "$TC"/gcc-${ARCH}-openwrt-linux-* 2>/dev/null | head -1)"
QT_DIR="$(ls -d "$TC"/qt-${ARCH}-openwrt-linux-* 2>/dev/null | head -1)"
[ -n "$GCC_DIR" ] || { echo "gcc toolchain not found: $TC/gcc-${ARCH}-openwrt-linux-*"; exit 1; }
[ -n "$QT_DIR" ] || { echo "qt toolchain not found: $TC/qt-${ARCH}-openwrt-linux-*"; exit 1; }

export PATH="$GCC_DIR/bin:$PATH"
export STAGING_DIR="$GCC_DIR"
GCC_BIN="$(ls "$GCC_DIR"/bin/*-openwrt-linux-gcc 2>/dev/null | head -1 || true)"
[ -n "$GCC_BIN" ] || { echo "compiler (*-openwrt-linux-gcc) not found in $GCC_DIR/bin"; exit 1; }
PREFIX="$(basename "$GCC_BIN" | sed 's/-gcc$//')"
STRIP="$(command -v "${PREFIX}-strip" || true)"
[ -n "$STRIP" ] || STRIP=true

echo "== qmake ARCH=$ARCH ($QT_DIR)"
# Shadow-build по архитектуре, чтобы разные ARCH не перетирали объекты друг друга.
OBJBUILD="$ROOT/build/$ARCH"
mkdir -p "$OBJBUILD"
cd "$OBJBUILD"
"$QT_DIR/bin/qmake" "$ROOT/homed-service-push/homed-push.pro"
make -j"$(nproc)"
BIN="$OBJBUILD/$NAME"
[ -f "$BIN" ] || { echo "binary not built: $BIN"; exit 1; }

echo "== packaging"
# Staging обязательно на Linux-ФС: на /mnt/d (drvfs) chmod игнорируется и файлы уходят с 777.
BUILD="$(mktemp -d "${TMPDIR:-/tmp}/homed-ipk.XXXXXX")"
mkdir -p "$BUILD/data" "$BUILD/control"
cp -a "$ROOT/homed-service-push/deploy/data/." "$BUILD/data/"
mkdir -p "$BUILD/data/usr/bin" "$BUILD/data/etc/init.d"
cp "$BIN" "$BUILD/data/usr/bin/$NAME"
$STRIP "$BUILD/data/usr/bin/$NAME" 2>/dev/null || true
cp "$ROOT/homed-service-push/deploy/procd/homed-push-agent" "$BUILD/data/etc/init.d/homed-push-agent"

# Нормальные права внутри пакета
find "$BUILD/data" -type d -exec chmod 755 {} +
find "$BUILD/data" -type f -exec chmod 644 {} +
chmod 755 "$BUILD/data/usr/bin/$NAME" "$BUILD/data/etc/init.d/homed-push-agent"
chmod 600 "$BUILD/data/etc/homed/homed-push.conf"

cp -a "$ROOT/homed-service-push/deploy/opkg/." "$BUILD/control/"
chmod 644 "$BUILD/control/control" "$BUILD/control/conffiles"
sed -i "s+^Version:.*+Version: $VERSION+" "$BUILD/control/control"
sed -i "s+^Architecture:.*+Architecture: $ARCH+" "$BUILD/control/control"
chmod 755 "$BUILD/control/postinst" "$BUILD/control/prerm"

echo "2.0" > "$BUILD/debian-binary"
tar --owner=0 --group=0 --numeric-owner -czf "$BUILD/control.tar.gz" -C "$BUILD/control" .
tar --owner=0 --group=0 --numeric-owner -czf "$BUILD/data.tar.gz" -C "$BUILD/data" .
tar --owner=0 --group=0 --numeric-owner -czf "$ROOT/dist/$PKG" -C "$BUILD" control.tar.gz data.tar.gz debian-binary

rm -rf "$BUILD"
echo "== done: $ROOT/dist/$PKG"
ls -la "$ROOT/dist/$PKG"
