#!/bin/bash
# Сборка homed-service-push 1.0.2 под все архитектуры: ipk+apk (OpenWrt) и deb (Debian/Ubuntu).
# Запуск в WSL: bash scripts/build-all.sh
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1
FAIL=0

IPK_ARCHS="arm_cortex-a7_neon-vfpv4 arm_cortex-a9_neon aarch64_generic mips_24kc mipsel_24kc"
DEB_ARCHS="amd64 arm64 aarch64 armhf riscv64"

for A in $IPK_ARCHS; do
  if ARCH="$A" bash scripts/build-ipk.sh > "/tmp/build-ipk-$A.log" 2>&1; then
    echo "ipk ok  $A"
  else
    echo "ipk FAIL $A"; tail -4 "/tmp/build-ipk-$A.log"; FAIL=1
  fi
  if ARCH="$A" bash scripts/build-apk.sh > "/tmp/build-apk-$A.log" 2>&1; then
    echo "apk ok  $A"
  else
    echo "apk FAIL $A"; tail -4 "/tmp/build-apk-$A.log"; FAIL=1
  fi
done

for A in $DEB_ARCHS; do
  if ARCH="$A" bash scripts/build-deb.sh > "/tmp/build-deb-$A.log" 2>&1; then
    echo "deb ok  $A"
  else
    echo "deb FAIL $A"; tail -4 "/tmp/build-deb-$A.log"; FAIL=1
  fi
done

echo "== dist:"
ls -la dist/ | grep 1.0.2
exit $FAIL
