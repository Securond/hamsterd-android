# homed-service-push

Push-агент для HOMEd на C++/Qt5 (замена python-агента `/root/homed-push/push_agent.py`).

Протокол 1:1 с python-агентом:

- MQTT-брокер homed (конфиг `[mqtt]`, по умолчанию localhost:1883, prefix=homed);
- will на `homed/push/agent` = `{"online":false}` (retain);
- при подключении и каждые 30 с: `homed/push/agent` = `{"online":true,"ts":...,"version":"1.1","install_id":...}` (retain);
- `homed/push/register` `{token, device}` -> `POST {api_base}/v1/register` (Authorization: Bearer key) ->
  при 200 `homed/push/last_register` (retain) `{"ok":true,"ts":...,"device":...,"install_id":...}`;
- `homed/push/notify` `{title, body, data?}` -> `POST {api_base}/v1/notify`;
- HTTP через `curl` (QProcess, заголовок с ключом передаётся curl через stdin `-K -`, не в аргументах);
- повтор 3 попытки на 429/5xx/сетевую ошибку (1 с, 3 с).

Конфиг: `/etc/homed/homed-push.conf` (INI):

```
[log]
enabled=false
file=/var/log/homed.log

[mqtt]
host=localhost
port=1883
username=
password=
prefix=homed
instance=

[push]
api_base=https://push.bond-ma.ru
install_id=ins_...
key=hp_...
ca_file=/etc/ssl/certs/ca-certificates.crt
topic_register=homed/push/register
topic_notify=homed/push/notify
topic_agent=homed/push/agent
topic_last_register=homed/push/last_register
```

## Сборка

Структура: `homed-common/` (u236/homed-service-common, коммит fd4c5e0) лежит рядом с `homed-service-push/`,
`.pro` подключает `../homed-common/homed-common.pri`.

В WSL Ubuntu 24.04 (x86_64):

```sh
mkdir -p ~/tc && cd ~/tc
curl -LO https://sandbox.u236.org/toolchain/gcc/gcc-arm_cortex-a7_neon-vfpv4-openwrt-linux-8.4.0-musl.tar.xz
curl -LO https://sandbox.u236.org/toolchain/qt/qt-arm_cortex-a7_neon-vfpv4-openwrt-linux-5.15.4-shared.tar.xz
tar xf gcc-*.tar.xz && tar xf qt-*.tar.xz

bash scripts/build-ipk.sh           # ARCH=<arch> -> dist/homed-service-push_1.0.1_<arch>.ipk (OpenWrt opkg)
ARCH=arm_cortex-a7_neon-vfpv4 bash scripts/build-apk.sh   # OpenWrt 25.12+ (apk-tools 3)
ARCH=amd64 bash scripts/build-deb.sh                      # Debian/Ubuntu (amd64|arm64|aarch64|armhf|riscv64)
```

Полный набор тулчейнов и грабли сборки под все архитектуры — в описании скриптов и в истории проекта
(для .deb и .apk нужны дополнительные тулчейны; см. комментарии в скриптах).

Готовый Qt собран без QNetworkAccessManager — поэтому HTTP только через `curl` (зависимость пакета).

## Установка на homed (OpenWrt)

```
opkg install --force-reinstall homed-service-push_1.0.0_arm_cortex-a7_neon-vfpv4.ipk
```

postinst делает `/etc/init.d/homed-push-agent enable && start`; init-скрипт procd запускает `/usr/bin/homed-push`.
Конфиг `/etc/homed/homed-push.conf` — conffile; при обновлении существующий файл сохраняется.

## Статус

- пакет: `homed-push`, версия 1.0.0, arch `arm_cortex-a7_neon-vfpv4`
- ipk: `homed-service-push_1.0.0_arm_cortex-a7_neon-vfpv4.ipk`
- прочие архитектуры (aarch64_generic, arm_cortex-a9_neon, mips/mipsel), APT/APK/entware — не делались.
