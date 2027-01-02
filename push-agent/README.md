# push-agent (homed-service-push)

Пакеты и исходники сервиса-агента push-уведомлений для HOMEd, версия **1.0.2**.
Внутри пакета: бинарь `/usr/bin/homed-push`, конфиг `/etc/homed/homed-push.conf`, init-скрипт
`/etc/init.d/homed-push-agent` (OpenWrt procd) или systemd-юнит `homed-push.service` (Debian/Ubuntu).
Зависимости: `homed-common`, `homed-qt`, `curl` (в .deb — `curl, homed-qt, libatomic1`).

## Что нового в 1.0.2

- Поле `image` в сообщении `homed/push/notify` (локальный путь к JPEG — в т.ч. результат шаблона
  `{{ camera | <id камеры> }}` homed-automation — или http(s)-URL): агент заливает картинку на
  релей (`POST /v1/image`, до 1 МБ) и кладёт `data.image` = публичный URL; при ошибке
  заливки пуш уходит без картинки (ничего не ломается).
- Совместимость: старые агенты (1.0.1) поле `image` игнорируют — пуш придёт без фото.
- Пакеты под все архитектуры (OpenWrt opkg/apk и Debian/Ubuntu .deb), скрипты сборки
  `scripts/build-ipk.sh`, `build-apk.sh`, `build-deb.sh` (+ `build-all.sh`, `check-dist.sh`).

## Исходники

- `service/` — Qt5-сервис `homed-service-push` (C++/MQTT/curl), рядом `homed-common/` (u236, своя лицензия),
  скрипты сборки в `service/scripts/`.
- `relay/` — сервер уведомлений (`server.py`, FCM HTTP v1): data-only пуши, приём/раздача картинок
  (`/v1/image`, `/v1/img/<id>.jpg`, TTL 3 дня) и управление установками (`pushctl.py`);
  ключ сервис-аккаунта в репозиторий не входит.
- `python-agent/` — запасной агент `push_agent.py` (python3-stdlib).

## Для OpenWrt с opkg (версии ниже 25.12)

| Архитектура | Файл | Размер, байт | SHA-256 |
|---|---|---|---|
| `aarch64_generic` | `homed-service-push_1.0.2_aarch64_generic.ipk` | 24991 | `4a574ab1e9440c769da61207cef2a1c709a9910060959be7317d2f29ad36656b` |
| `arm_cortex-a7_neon-vfpv4` | `homed-service-push_1.0.2_arm_cortex-a7_neon-vfpv4.ipk` | 24087 | `a6e77f8f11c5cb93b25e9fb8df4aa5f1c915294e40829eb3862f5c173abd7264` |
| `arm_cortex-a9_neon` | `homed-service-push_1.0.2_arm_cortex-a9_neon.ipk` | 23995 | `e3095136dfa771905d441dc837bdc57f73b4f516ea63c2045550cbab62c1e3ab` |
| `mips_24kc` | `homed-service-push_1.0.2_mips_24kc.ipk` | 26422 | `f0f184922e9dfbdd2a344f3010b268839906666a30d207905d0c9560ccf2c9aa` |
| `mipsel_24kc` | `homed-service-push_1.0.2_mipsel_24kc.ipk` | 26474 | `3ba48a28142bb830098e0b0e1322d0e851424bcdf5b1b399e855a3b884877d29` |

Установка: `opkg install --force-reinstall homed-service-push_1.0.2_<arch>.ipk`

## Для OpenWrt 25.12 и новее (менеджер пакетов apk)

| Архитектура | Файл | Размер, байт | SHA-256 |
|---|---|---|---|
| `aarch64_generic` | `homed-service-push_1.0.2_aarch64_generic.apk` | 25008 | `dc0143de21928ffd14fdbd1c09850090fe70942508fd981136da9433bfa10951` |
| `arm_cortex-a7_neon-vfpv4` | `homed-service-push_1.0.2_arm_cortex-a7_neon-vfpv4.apk` | 23941 | `51269e4224ed679c59b2fa331ad682e40e4f04997ab507261f640601652f4e49` |
| `arm_cortex-a9_neon` | `homed-service-push_1.0.2_arm_cortex-a9_neon.apk` | 23909 | `185f68e46af3b26ce334479f5aae21180987c65128e2b40c51d41cb468ec05dd` |
| `mips_24kc` | `homed-service-push_1.0.2_mips_24kc.apk` | 26122 | `d232f45001e6ed71475bdcdea8fd7641fc3383d39719dcfbf99a9e79038dd95f` |
| `mipsel_24kc` | `homed-service-push_1.0.2_mipsel_24kc.apk` | 26198 | `410db32c5c66ee115d805344274fa0a62bd4fcc9bca50fd5d9d4be63a3c6314b` |

Установка: `apk add --allow-untrusted homed-service-push_1.0.2_<arch>.apk`

## Для Debian/Ubuntu (apt, apt.homed.dev)

| Архитектура | Файл | Размер, байт | SHA-256 |
|---|---|---|---|
| `amd64` | `homed-service-push_1.0.2_amd64.deb` | 23076 | `95c71f013b85fecca8308311e7938ce0e64d94462f6d30fda0d4ca231a81c7ba` |
| `arm64` | `homed-service-push_1.0.2_arm64.deb` | 22966 | `a828822296ced508dbb8e15cf6cd0389f7975f51d3b6e3d83ee1d6e4d3c089c9` |
| `aarch64` | `homed-service-push_1.0.2_aarch64.deb` | 22972 | `4337e0a3deb9a7cfa60436de71a8c9280e6b28c49f35636f49d1c0150562f8f5` |
| `armhf` | `homed-service-push_1.0.2_armhf.deb` | 22160 | `9a7b5f1753acb32e24e9365f03bc88fca87ea7ce4fcb81ce59f9025d2a3b3d16` |
| `riscv64` | `homed-service-push_1.0.2_riscv64.deb` | 22852 | `77268fbbe1e08265debff0a6d5c87e037f4c8cdd0e2971bac76d6961248595af` |

Установка: `dpkg -i homed-service-push_1.0.2_<arch>.deb` (служба systemd `homed-push.service`).

Архитектуру устройства показывает `opkg print-architecture` (opkg), `/etc/apk/arch` (apk) или
`dpkg --print-architecture` (Debian). Приложение HAMSTERd при установке агента из настроек само
выбирает формат и файл под архитектуру homed. Все пакеты также лежат на
https://push.bond-ma.ru/agent/ . Обновление сохраняет конфиг `/etc/homed/homed-push.conf`.
