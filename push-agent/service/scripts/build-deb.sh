#!/bin/bash
# Сборка homed-service-push в .deb (Debian/Ubuntu, apt.homed.dev).
# Запуск: ARCH=amd64 bash scripts/build-deb.sh
# ARCH: amd64 | arm64 | aarch64 | armhf | riscv64   (Debian-имена; arm64 и aarch64 — один бинарь)
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NAME=homed-push
PKGNAME=homed-service-push
VERSION=1.0.2
ARCH="${ARCH:?укажите ARCH=amd64|arm64|aarch64|armhf|riscv64}"
TC="${TC:-$HOME/tc}"
PKG="${PKGNAME}_${VERSION}_${ARCH}.deb"

case "$ARCH" in
  amd64) TB=amd64 ;;
  arm64|aarch64) TB=aarch64 ;;
  armhf) TB=armhf ;;
  riscv64) TB=riscv64 ;;
  *) echo "неизвестная ARCH: $ARCH"; exit 1 ;;
esac

BUILD="$ROOT/build/deb-$TB"
mkdir -p "$BUILD"
cd "$BUILD"

# --- тулчейн под целевую сборку ---
case "$TB" in
  aarch64)
    GCC="$TC/gcc-aarch64-none-linux-gnu-10.2.0"
    QTD="$TC/qt-aarch64-linux-gnu-5.15.4-shared"
    export PATH="$GCC/bin:$PATH" STAGING_DIR="$GCC"
    STRIP="$(ls "$GCC"/bin/*-strip | head -1)"
    ;;
  armhf)
    GCC="$TC/gcc-arm-linux-gnuebihf-9.4.0"
    QTD="$TC/qt-arm-linux-gnueabihf-5.15.4-shared"
    export PATH="$GCC/bin:$PATH" STAGING_DIR="$GCC"
    STRIP="$(ls "$GCC"/bin/*-strip | head -1)"
    ;;
  amd64)
    # glibc 2.31 / gcc-10 (как в CI HOMEd): Debian 11 (bullseye) root, распакованный в ~/tc
    BR="$TC/bullseye-amd64-root"
    BB="$BR/usr/lib/gcc/x86_64-linux-gnu/10"
    SHIM="$TC/shims-amd64"
    mkdir -p "$SHIM"
    for c in gcc g++; do
      bin="$BR/usr/bin/x86_64-linux-gnu-${c}-10"
      printf '#!/bin/sh\nexec %s --sysroot=%s -B%s -B%s/usr/lib/x86_64-linux-gnu "$@"\n' "$bin" "$BR" "$BB" "$BR" > "$SHIM/$c"
      chmod +x "$SHIM/$c"
    done
    export PATH="$SHIM:/usr/bin:/bin"
    QTD="$TC/qt-amd64-linux-5.15.4-shared"
    # Sandbox-Qt для amd64 собран с ICU/glib/pcre2, а штатный homed-qt — без них:
    # линкуемся с настоящими библиотеками из homed-qt (как на устройстве).
    HQ="$TC/amd64-homed-qt-libs"
    [ -d "$HQ/usr/lib" ] || { echo "нет homed-qt libs: $HQ (распаковать homed-qt_..._amd64.deb)"; exit 1; }
    STRIP="strip"
    ;;
  riscv64)
    RR="$TC/riscv64-root"
    RSHIM="$TC/shims-riscv64"
    mkdir -p "$RSHIM"
    for c in gcc g++; do
      bin="$RR/usr/bin/riscv64-linux-gnu-${c}-13"
      printf '#!/bin/sh\nexec %s --sysroot=%s -B%s/usr/lib/gcc-cross/riscv64-linux-gnu/13 "$@"\n' "$bin" "$RR" "$RR" > "$RSHIM/riscv64-linux-gnu-$c"
      chmod +x "$RSHIM/riscv64-linux-gnu-$c"
    done
    export PATH="$RSHIM:$RR/usr/bin:/usr/bin:/bin"
    export LD_LIBRARY_PATH="$TC/riscv64-hostlibs${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
    QTD="$TC/qt-riscv64-linux-gnu-5.15.4-shared"
    STRIP="$RR/usr/bin/riscv64-linux-gnu-strip"
    ;;
esac

[ -d "$QTD" ] || { echo "нет Qt: $QTD"; exit 1; }

echo "== qmake tb=$TB arch=$ARCH ($QTD)"
"$QTD/bin/qmake" "$ROOT/homed-service-push/homed-push.pro"
if [ "$TB" = "amd64" ]; then
  sed -i "s|$QTD/lib/libQt5|$HQ/usr/lib/libQt5|g; /^LIBS/ s|-L$QTD/lib|-L$HQ/usr/lib -L$QTD/lib|" Makefile
fi
make -j"$(nproc)"
BIN="$BUILD/$NAME"
[ -f "$BIN" ] || { echo "binary not built: $BIN"; exit 1; }
"$STRIP" "$BIN" 2>/dev/null || true

echo "== packaging $ARCH"
STAGE="$(mktemp -d "${TMPDIR:-/tmp}/homed-deb.XXXXXX")"
trap 'rm -rf "$STAGE"' EXIT
DATA="$STAGE/data"
mkdir -p "$DATA/usr/bin" "$DATA/etc/homed" "$DATA/lib/systemd/system" "$DATA/DEBIAN"
cp "$BIN" "$DATA/usr/bin/$NAME"
cp "$ROOT/homed-service-push/deploy/data/etc/homed/homed-push.conf" "$DATA/etc/homed/homed-push.conf"
cp "$ROOT/homed-service-push/deploy/systemd/homed-push.service" "$DATA/lib/systemd/system/homed-push.service"

find "$DATA" -type d -exec chmod 755 {} +
find "$DATA/usr/bin" "$DATA/etc/homed" "$DATA/lib/systemd/system" -type f -exec chmod 644 {} +
chmod 755 "$DATA/usr/bin/$NAME"
chmod 600 "$DATA/etc/homed/homed-push.conf"

cat > "$DATA/DEBIAN/control" <<EOF
Package: $PKGNAME
Version: $VERSION
Architecture: $ARCH
Maintainer: Max Bond <bond-ma.ru>
Depends: curl, homed-qt, libatomic1
Section: misc
Priority: standard
Description: HOMEd Push Agent - MQTT (homed) to HTTPS push relay
EOF

printf '/etc/homed/homed-push.conf\n' > "$DATA/DEBIAN/conffiles"

cat > "$DATA/DEBIAN/postinst" <<'EOF'
#!/bin/bash

systemctl daemon-reload
systemctl enable homed-push.service
systemctl start homed-push.service

exit 0
EOF

cat > "$DATA/DEBIAN/prerm" <<'EOF'
#!/bin/bash

systemctl stop homed-push.service
systemctl disable homed-push.service

exit 0
EOF
chmod 755 "$DATA/DEBIAN/postinst" "$DATA/DEBIAN/prerm"

( cd "$DATA" && find usr etc lib -type f -print0 | sort -z | xargs -0 md5sum > DEBIAN/md5sums )

mkdir -p "$ROOT/dist"
dpkg-deb --root-owner-group --build "$DATA" "$ROOT/dist/$PKG" >/dev/null
ls -la "$ROOT/dist/$PKG"
