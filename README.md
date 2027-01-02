# HAMSTERd

Мобильный клиент для системы умного дома [HOMEd](https://wiki.homed.dev/) (сервис `homed-web`).
Лёгкое нативное приложение: Java 8, собственный WebSocket-клиент и графики на `Canvas`;
push-уведомления — через Firebase Cloud Messaging, камеры — снимками и живым потоком WebRTC
(APK ~13.5 МБ). Инструкции по пушам и камерам — в [Wiki](../../wiki).

## Возможности

- **Дашборды HOMEd** — плитки-карточки (как в Home Assistant) в адаптивной сетке: переключатели,
  датчики, регуляторы. Правка: добавление/удаление плиток, размер, перетаскивание (drag & drop).
- **Устройства по сервисам** (Zigbee, Custom, …) — сущности одного устройства собраны в одну
  плитку-карточку: по умолчанию только важное (выключатель, температура, мощность, напряжение, ток,
  энергия, батарея…), остальное раскрывается тапом по карточке. В правке — выбор сущностей
  для плитки.
- **Графики Recorder** — ступенчатые графики с «красивыми» делениями осей, сеткой и тапом по точке
  (время · значение); периоды 1ч / 24ч / 7д / 30д. Полноценные плитки-графики прямо на дашборде.
  У датчиков с историей в recorder на карточке — значок 📈, тап открывает график.
- **Автоматизации** — список, запуск сцен, вкл/выкл, удаление и визуальный конструктор
  «триггеры → условия → действия» (без ручного редактирования JSON) с шаблонами.
- **Настройки** — адрес/порт/HTTPS/путь (в т.ч. доступ через домен и reverse proxy),
  логин/пароль, **код 2FA (TOTP)**, проверка версий сервисов HOMEd по репозиторию пакетов
  и обновление выбранных сервисов на выбранном хосте (через сервис automation).
- **Камеры HOMEd** (сервис `homed-camera`) — плитка камеры на дашборде (снимок раз в секунду);
  тап — полный экран с живым потоком **WebRTC** (1080p, ~24 к/с), зум двумя пальцами и двойным
  тапом, перетаскивание, кнопка ⛶ — на весь экран без заголовка и системных панелей; при недоступности
  живого потока — автоматический откат на снимки. Кадры качаются только для открытой вкладки.
- **Push-уведомления** из автоматизаций HOMEd (действие `mqtt` → `homed/push/notify`): штамп
  времени, свой id у каждого уведомления, список «Пришедшие уведомления» при открытии приложения,
  **фото камеры в пуше** (`"image": "{{ camera | <id камеры> }}"`, нужен `homed-service-push` 1.0.2+).
  Установка/обновление push-агента на HOMEd — из настроек приложения.
- **Обновление приложения** — проверка GitHub Releases при запуске: в шапке появляется 🔔,
  тап — «Скачать и установить».
- **Гостевой режим** — если аккаунт гостевой, доступны только дашборды и данные recorder.
- Поддержка домена / reverse proxy (SNI, путь URL, WSS), тёмная тема, портрет и ландшафт.

## Скриншоты

| Дашборд | Устройства | График Recorder | Настройки (push) |
|---|---|---|---|
| ![Дашборд](docs/screenshots/01-dashboard.png) | ![Устройства](docs/screenshots/02-devices.png) | ![График](docs/screenshots/04-chart.png) | ![Настройки](docs/screenshots/06-settings.png) |

**1.0:** камеры и пуши с фото —

| Уведомления с кадрами | Пришедшие уведомления | Камера: полный экран | Режим ⛶ |
|---|---|---|---|
| ![Уведомления](docs/screenshots/release-1.0/push-shade-grouped.jpg) | ![Список](docs/screenshots/release-1.0/incoming-push-list.jpg) | ![Камера](docs/screenshots/release-1.0/camera-fullscreen.jpg) | ![⛶](docs/screenshots/release-1.0/camera-immersive.jpg) |

## Установка

1. Скачайте последний `HAMSTERd-*.apk` из [Releases](../../releases/latest).
2. Разрешите установку из неизвестных источников и установите APK.
3. В приложении укажите адрес сервера HOMEd Web (обычно порт `8080`), логин и пароль
   (если включена двухфакторная аутентификация — введите 6-значный код TOTP).

Для доступа через интернет (reverse proxy) включите **HTTPS/WSS** и при необходимости укажите путь
URL, например `/homed/`. В nginx проксируйте WebSocket:

```nginx
location /homed/ {
    proxy_pass http://192.168.1.10:8080/;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_read_timeout 3600s;
}
```

## Сборка

Без Gradle: `javac → d8 → aapt → zipalign → apksigner`.

Требования: Android SDK (build-tools 34, platform android-34), JDK 17, python3.

```bash
ANDROID_HOME=/path/to/android-sdk bash build.sh
# или явно:
ANDROID_HOME=... BUILD_TOOLS_VERSION=34.0.0 JAVAC=javac JAVA=java KEYTOOL=keytool bash build.sh
```

На выходе: `homed.apk` и копия `HAMSTERd-<версия>.apk`.
Версия задаётся в `AndroidManifest.xml` (`versionCode` / `versionName`).
Подпись — локальный debug-keystore (`~/.android/debug.keystore`, создаётся автоматически).

## Как это работает

Приложение общается только с сервисом `homed-web`:

1. `POST /` с формой `username=…&password=…[&code=<TOTP>]` → cookie `homed-auth-token`.
2. WebSocket `ws(s)://host:port/` → `{"action":"subscribe"|"publish","topic":"…","message":{…}}`.
3. Топики HOMEd: `status/web` (дашборды), `status/<сервис>` (сервисы и автоматизации),
   `expose/…`, `fd/…`, `device/…`, `service/…`, `command/<сервис>` (команды),
   `command/recorder` + `recorder` (данные графиков), `event/…` (ошибки сервисов).

## Структура

```
src/ru/community/homed/
  MainActivity.java     корневая Activity (экран подключения / основной экран)
  ConnectView.java      экран подключения (адрес, порт, HTTPS, путь, 2FA)
  Settings.java         локальные настройки (SharedPreferences)
  HomedClient.java      HTTP-логин, WebSocket, подписки, команды устройств, рекордер
  WsClient.java         минимальный WebSocket-клиент (Socket/SSLSocket, SNI, TLS)
  Model.java            модель: сервисы, устройства, expose/fd, автоматизации, дашборды
  MainView.java         основной экран: шторка-меню, дашборды, плитки, графики,
                        автоматизации, настройки, обновления
  Tile.java / TileGrid.java  плитки и адаптивная сетка (drag&drop, resize)
  Controls.java         интерактивные строки сущностей (switch, слайдер, select…)
  ChartView.java        Canvas-график (деления, сетка, ступенчатая линия, тап-подсказка)
  MiniChartView.java    спарклайн для плитки
  AutomationEditor.java визуальный конструктор автоматизаций
  Dialogs.java          пикеры с поиском, диалоги
  Ui.java               цвета, размеры, форматирование значений, декодирование HTML-сущностей
  ApkProvider.java      раздача скачанного APK установщику (без androidx)
```

## О проекте

Приложение разрабатывается **с помощью ИИ** (AI-assisted development) и может содержать ошибки.
Поставляется **как есть** (as is), без каких-либо гарантий. Пользуйтесь на свой страх и риск.

## Полезные ссылки

- HOMEd — оригинальный проект (u236): [wiki.homed.dev](https://wiki.homed.dev/) · [GitHub](https://github.com/u236)
- Сообщество HOMEd: [community.homed.dev](https://community.homed.dev/)
- Telegram-канал / группа HOMEd: [t.me/homed_chat](https://t.me/homed_chat)
- Сайт разработчика: [aiai.bond-ma.ru](https://aiai.bond-ma.ru/)

## Лицензия

[MIT](LICENSE)

## Push-уведомления (FCM)

Уведомления от HOMEd приходят через Firebase Cloud Messaging. Схема:

- приложение получает FCM-токен (Firebase Messaging SDK) и отправляет его своему homed
  через WebSocket в топик `homed/push/register` (`{"token": "...", "device": "..."}`);
- на homed работает агент `homed-push-agent` (сервис `homed-service-push`): пересылает
  регистрации и события на сервер уведомлений с ключом своей установки;
- сервер уведомлений отправляет сообщения через FCM HTTP v1 (`projects/homed-android`);
- адрес сервера уведомлений в приложении не задан: агент ставится по кнопке из приложения,
  ключ установки получается автоматически.

Включение: Настройки → «Уведомления (push)» → «Включить уведомления» (Android 13+ спросит разрешение;
если ранее отказали — откроются системные настройки приложения).

Отправить пуш из автоматизации HOMEd: добавьте действие, публикующее MQTT-сообщение в топик
`homed/push/notify` (в терминах homed-web — `push/notify`) с JSON `{"title": "Заголовок", "body": "Текст"}`
(можно добавить `"data": {...}`).

Сборка: `ANDROID_HOME=... JAVA_HOME=... bash build.sh` — зависимости FCM тянутся `tools/fetch_deps.py`
в `third_party/` (кэш), ресурсы из `google-services.json` генерирует `tools/gen_google_services.py`.

## Исходники и пакеты push-агента

В репозитории, в каталоге [`push-agent/`](push-agent/README.md):

- `push-agent/*.ipk`, `*.apk`, `*.deb` — собранные пакеты сервиса `homed-service-push` версии 1.0.1
  под все официальные архитектуры HOMEd (OpenWrt opkg, OpenWrt 25.12+ apk, Debian/Ubuntu apt);
- `push-agent/service/` — исходники Qt-сервиса (`homed-service-push` + `homed-common`) и скрипты сборки
  `build-ipk.sh`, `build-apk.sh`, `build-deb.sh`;
- `push-agent/relay/` — сервер уведомлений (`server.py`) и утилита управления `pushctl.py`;
- `push-agent/python-agent/` — запасной python-агент `push_agent.py`.
