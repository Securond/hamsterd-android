# push-agent (homed-service-push)

Пакеты и исходники сервиса-агента push-уведомлений для HOMEd, версия **1.0.1**.
Внутри пакета: бинарь `/usr/bin/homed-push`, конфиг `/etc/homed/homed-push.conf`, init-скрипт
`/etc/init.d/homed-push-agent` (OpenWrt procd) или systemd-юнит `homed-push.service` (Debian/Ubuntu).
Зависимости: `homed-common`, `homed-qt`, `curl` (в .deb — `curl, homed-qt, libatomic1`).

## Исходники

- `service/` — Qt5-сервис `homed-service-push` (C++/MQTT/curl), рядом `homed-common/` (u236, своя лицензия),
  скрипты сборки `scripts/build-ipk.sh`, `scripts/build-apk.sh`, `scripts/build-deb.sh`.
- `relay/` — сервер уведомлений (`server.py`, FCM HTTP v1) и управление установками (`pushctl.py`);
  ключ сервис-аккаунта в репозиторий не входит.
- `python-agent/` — запасной агент `push_agent.py` (python3-stdlib).

## Для OpenWrt с opkg (версии ниже 25.12)

| Архитектура OpenWrt | Файл | Размер, байт | SHA-256 |
|---|---|---|---|
| `aarch64_generic` | `homed-service-push_1.0.1_aarch64_generic.ipk` | 23675 | `873e4877471e85d35409344d21ef36b34973826b37307f18980327d707058c13` |
| `arm_cortex-a7_neon-vfpv4` | `homed-service-push_1.0.1_arm_cortex-a7_neon-vfpv4.ipk` | 22653 | `204c10338e53b38b4e25bec1b5c0e96760b4c6a72185c4a66fea86d4569d68a7` |
| `arm_cortex-a9_neon` | `homed-service-push_1.0.1_arm_cortex-a9_neon.ipk` | 22827 | `ea2664ef5bb4872b244703670a50bfd459c80bcb981081915b7e5847a1d549f3` |
| `mips_24kc` | `homed-service-push_1.0.1_mips_24kc.ipk` | 25005 | `fb7210c006d75c30397ba927ecef6c8fba26a61aae0b822cae2e1ccfaf6df550` |
| `mipsel_24kc` | `homed-service-push_1.0.1_mipsel_24kc.ipk` | 24888 | `0be05d18c02e49a92ee4e3da2bf022522cf5f79f7eaf853659acfab9b52d26f1` |

Установка: `opkg install --force-reinstall homed-service-push_1.0.1_<arch>.ipk`

## Для OpenWrt 25.12 и новее (менеджер пакетов apk)

| Архитектура OpenWrt | Файл | Размер, байт | SHA-256 |
|---|---|---|---|
| `aarch64_generic` | `homed-service-push_1.0.1_aarch64_generic.apk` | 23746 | `b079e9c12fd2a94ecf200fd9b8345c3fb3fdd94aa322450253fdbdf73e2f358b` |
| `arm_cortex-a7_neon-vfpv4` | `homed-service-push_1.0.1_arm_cortex-a7_neon-vfpv4.apk` | 22668 | `1d0441418170b0592109a1734fa95cfabda7236eaa8f1bd7d8b001dc99b1f98f` |
| `arm_cortex-a9_neon` | `homed-service-push_1.0.1_arm_cortex-a9_neon.apk` | 22594 | `bfb6d0580ec54bfcd9312a7ab5bef51d6b96eaaa377213790b5e2b7739a61213` |
| `mips_24kc` | `homed-service-push_1.0.1_mips_24kc.apk` | 24724 | `cea03f13c1a847abf147bcb20d9e2095fca587c73eda121b15c054a2e184980c` |
| `mipsel_24kc` | `homed-service-push_1.0.1_mipsel_24kc.apk` | 24723 | `5c098120259f16f34f2134518d818d814bcd0dd4629c8758660d0722c9ee35ae` |

Установка: `apk add --allow-untrusted homed-service-push_1.0.1_<arch>.apk`

## Для Debian/Ubuntu (apt, apt.homed.dev)

| Архитектура Debian | Файл | Размер, байт | SHA-256 |
|---|---|---|---|
| `amd64` | `homed-service-push_1.0.1_amd64.deb` | 21554 | `10b191e03b363799a50a42c4fd40461eb479b800496fec41a5e370fb90cf4453` |
| `arm64` | `homed-service-push_1.0.1_arm64.deb` | 21806 | `dbea980d0c89d3686cb7e32c9004c1f259f44e20de039f24741e2461c3df578e` |
| `aarch64` | `homed-service-push_1.0.1_aarch64.deb` | 21814 | `0d1c7ac8dae21dfd7d7d9adb3dbdba51f26aeeac9161b11588596b8d8ceed9bd` |
| `armhf` | `homed-service-push_1.0.1_armhf.deb` | 21330 | `a32843e0d15fa673c3e1c097cb4071eb5ee97d6166ecb18b7c5d12da01980407` |
| `riscv64` | `homed-service-push_1.0.1_riscv64.deb` | 21438 | `9066d6939af014f300d5bece5e5456214ac9e7638c255c6660a10fba2641db06` |

Установка: `dpkg -i homed-service-push_1.0.1_<arch>.deb` (служба systemd `homed-push.service`).

Архитектуру устройства показывает `opkg print-architecture` (opkg), `/etc/apk/arch` (apk) или
`dpkg --print-architecture` (Debian). Приложение HAMSTERd при установке агента из настроек само
выбирает формат и файл под архитектуру homed.
