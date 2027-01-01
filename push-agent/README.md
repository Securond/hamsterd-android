# push-agent (homed-service-push)

Пакеты `opkg` сервиса-агента push-уведомлений для HOMEd (OpenWrt), версия **1.0.1**.

Внутри пакета: бинарь `/usr/bin/homed-push`, конфиг `/etc/homed/homed-push.conf`,
init-скрипт `/etc/init.d/homed-push-agent` (procd). Зависимости: `homed-common`, `homed-qt`, `curl`.

| Архитектура OpenWrt | Файл | Размер, байт | SHA-256 |
|---|---|---|---|
| `aarch64_generic` | `homed-service-push_1.0.1_aarch64_generic.ipk` | 23675 | `873e4877471e85d35409344d21ef36b34973826b37307f18980327d707058c13` |
| `arm_cortex-a7_neon-vfpv4` | `homed-service-push_1.0.1_arm_cortex-a7_neon-vfpv4.ipk` | 22653 | `204c10338e53b38b4e25bec1b5c0e96760b4c6a72185c4a66fea86d4569d68a7` |
| `arm_cortex-a9_neon` | `homed-service-push_1.0.1_arm_cortex-a9_neon.ipk` | 22827 | `ea2664ef5bb4872b244703670a50bfd459c80bcb981081915b7e5847a1d549f3` |
| `mips_24kc` | `homed-service-push_1.0.1_mips_24kc.ipk` | 25005 | `fb7210c006d75c30397ba927ecef6c8fba26a61aae0b822cae2e1ccfaf6df550` |
| `mipsel_24kc` | `homed-service-push_1.0.1_mipsel_24kc.ipk` | 24888 | `0be05d18c02e49a92ee4e3da2bf022522cf5f79f7eaf853659acfab9b52d26f1` |

Установка на устройстве: `opkg install --force-reinstall homed-service-push_1.0.1_<arch>.ipk`
(архитектуру устройства показывает `opkg print-architecture`).
Приложение HAMSTERd при установке агента из настроек само выбирает файл под архитектуру homed.
