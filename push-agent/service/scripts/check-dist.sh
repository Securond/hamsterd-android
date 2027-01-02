#!/bin/bash
cd "$(dirname "$0")/../dist" || exit 1
for f in homed-service-push_1.0.2_*.ipk; do
  printf "%s: " "$f"
  tmp=$(mktemp -d)
  tar -xzf "$f" -C "$tmp"
  ctl=$(tar -xzOf "$tmp/control.tar.gz" ./control 2>/dev/null || tar -xzOf "$tmp/control.tar.gz" control 2>/dev/null)
  echo "$ctl" | grep -E "^(Version|Architecture):" | tr '\n' ' '
  echo
  rm -rf "$tmp"
done
for f in homed-service-push_1.0.2_*.deb; do
  printf "%s: " "$f"
  dpkg-deb -f "$f" Version Architecture | tr '\n' ' '
  echo
done
for f in homed-service-push_1.0.2_*.apk; do
  printf "%s: %s bytes\n" "$f" "$(stat -c %s "$f")"
done
