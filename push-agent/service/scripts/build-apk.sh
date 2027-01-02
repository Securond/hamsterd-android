#!/bin/bash
# Сборка homed-service-push в формат apk (OpenWrt 25.12+, apk-tools 3, ADB).
# Требует уже собранный бинарь build/<ARCH>/homed-push (см. scripts/build-ipk.sh).
# Запуск: ARCH=arm_cortex-a7_neon-vfpv4 APK=/path/to/host/apk bash scripts/build-apk.sh
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NAME=homed-push
PKGNAME=homed-service-push
VERSION=1.0.2
ARCH="${ARCH:-arm_cortex-a7_neon-vfpv4}"
APK="${APK:-$HOME/owrt-imgb/stage/openwrt-imagebuilder-25.12.0-x86-64.Linux-x86_64/staging_dir/host/bin/apk}"
HOSTBIN="$(dirname "$APK")"
[ -x "$HOSTBIN/fakeroot" ] && export PATH="$HOSTBIN:$PATH" && export STAGING_DIR_HOST="$(dirname "$HOSTBIN")"
PKG="${PKGNAME}_${VERSION}_${ARCH}.apk"

BIN="$ROOT/build/$ARCH/$NAME"
[ -f "$BIN" ] || { echo "binary not built: $BIN (сначала ARCH=$ARCH bash scripts/build-ipk.sh)"; exit 1; }
[ -x "$APK" ] || [ -f "$APK" ] || { echo "host apk not found: $APK (задайте APK=...)"; exit 1; }

echo "== staging ARCH=$ARCH"
# Staging на Linux-ФС: на /mnt/d chmod игнорируется.
BUILD="$(mktemp -d "${TMPDIR:-/tmp}/homed-apk.XXXXXX")"
trap 'rm -rf "$BUILD"' EXIT
mkdir -p "$BUILD/data/usr/bin" "$BUILD/data/etc/init.d" "$BUILD/data/etc/homed" "$BUILD/scripts"
cp "$BIN" "$BUILD/data/usr/bin/$NAME"
cp "$ROOT/homed-service-push/deploy/procd/homed-push-agent" "$BUILD/data/etc/init.d/homed-push-agent"
cp "$ROOT/homed-service-push/deploy/data/etc/homed/homed-push.conf" "$BUILD/data/etc/homed/homed-push.conf"
find "$BUILD/data" -type d -exec chmod 755 {} +
find "$BUILD/data" -type f -exec chmod 644 {} +
chmod 755 "$BUILD/data/usr/bin/$NAME" "$BUILD/data/etc/init.d/homed-push-agent"
chmod 600 "$BUILD/data/etc/homed/homed-push.conf"

# lifecycle-скрипты apk (аналоги opkg postinst/prerm)
cat > "$BUILD/scripts/post-install" <<'EOF'
#!/bin/sh
{ /etc/init.d/homed-push-agent enable && /etc/init.d/homed-push-agent start; } || true
exit 0
EOF
cat > "$BUILD/scripts/pre-deinstall" <<'EOF'
#!/bin/sh
{ /etc/init.d/homed-push-agent stop && /etc/init.d/homed-push-agent disable; } || true
exit 0
EOF
chmod 755 "$BUILD/scripts/post-install" "$BUILD/scripts/pre-deinstall"

# Нормализуем mtime для воспроизводимости.
find "$BUILD/data" "$BUILD/scripts" -exec touch -h -d "@1700000000" {} +

mkdir -p "$ROOT/dist"
echo "== packaging"
# --xattrs=false: не тащить xattr хоста в пакет; fakeroot -> владелец root:root.
fakeroot "$APK" mkpkg \
  --info "name:$PKGNAME" \
  --info "version:$VERSION" \
  --info "arch:$ARCH" \
  --info "description:HOMEd Push Agent - MQTT (homed) to HTTPS push relay" \
  --info "maintainer:Max Bond <bond-ma.ru>" \
  --info "depends:homed-common homed-qt curl" \
  --no-xattrs \
  --script post-install:"$BUILD/scripts/post-install" \
  --script pre-deinstall:"$BUILD/scripts/pre-deinstall" \
  --files "$BUILD/data" \
  --output "$ROOT/dist/$PKG"

ls -la "$ROOT/dist/$PKG"
