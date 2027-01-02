# HAMSTERd 1.0

Крупное обновление: **камеры HOMEd в дашбордах** и **push-уведомления с фотографией камеры**.

## Что нового

### 📷 Камеры HOMEd в дашбордах

- Плитка камеры (сервис `homed-camera`) на дашборде: снимок с камеры раз в секунду.
- Тап по плитке — **полный экран**: сразу подключается **живой поток WebRTC** (сервис camera → go2rtc),
  1920×1080, ~24 к/с, плавное видео; на время подключения — заглушка «подключение к потоку…».
- **Зум и перетаскивание**: щипок двумя пальцами, двойной тап (2× ↔ 1×); при переходе со снимков
  на живое видео масштаб сохраняется.
- Кнопка **⛶** — видео на весь экран: скрываются заголовок и системные панели (статус-бар, навигация).
  Выход — плавающая кнопка **⤡** или системный «Назад».
- Если живой поток поднять не удалось — автоматический откат на снимки (камера всё равно видна).
- Экономия трафика и батареи: кадры качаются только для открытой сейчас вкладки, не в фоне
  и не под полноэкранным просмотром; живой поток идёт только в полном экране.

### 🖼 Пуш-уведомления с фото камеры

- В автоматизации HOMEd можно добавить в сообщение пуша поле
  `"image": "{{ camera | <id камеры> }}"` — HOMEd сам возьмёт кадр с камеры на момент события.
- Приложение показывает уведомление **с фотографией** (BigPictureStyle) и превью в плашке.
- Работает и при закрытом приложении (кадр загружается через push-релей).

### 🕒 Уведомления: время и история

- **Штамп времени** в уведомлении («… · ЧЧ:ММ») и системное время уведомления.
- У каждого уведомления свой id — несколько пушей больше не перекрывают друг друга.
- Уведомления, пришедшие при закрытом/свёрнутом приложении, запоминаются: при открытии приложения
  показывается диалог **«Пришедшие уведомления (N)»** — хронологический список с временем и кнопкой
  «Прочитано».
- Push-релей переведён на data-only FCM (уведомление строит само приложение).

### 🧱 Сервис `homed-service-push` 1.0.2

- Пакеты под **все архитектуры**: `.ipk` (opkg) и `.apk` (OpenWrt 25+/apk-tools) —
  `arm_cortex-a7_neon-vfpv4`, `arm_cortex-a9_neon`, `aarch64_generic`, `mips_24kc`, `mipsel_24kc`;
  `.deb` (Debian/Ubuntu) — `amd64`, `arm64`, `aarch64`, `armhf`, `riscv64`.
  Пакеты также лежат в `push-agent/` этого репозитория.
- Новое: поле `image` (локальный путь к JPEG или http(s)-URL, до 1 МБ) → заливка в релей → `data.image`.
- **Совместимость**: старый сервис (≤ 1.0.1) поле `image` игнорирует — пуш придёт без фото,
  ничего не ломается. Новый сервис при ошибке заливки тоже откатывается на пуш без фото.
- Обновление сохраняет конфиг (`/etc/homed/homed-push.conf` не перезаписывается).

### ⚠️ Обновите push-сервис

Для пушей с фотографией нужен **`homed-service-push` 1.0.2+** на контроллере HOMEd:
в приложении → настройки push → **«Переустановить push-агент на homed»** (или вручную — см. Wiki).

## Скриншоты

<table>
<tr>
<td align="center" valign="top"><a href="screenshots/release-1.0/thumbs/push-shade-grouped.jpg"><img src="screenshots/release-1.0/thumbs/push-shade-grouped.jpg" width="220" alt="Сгруппированные уведомления в шторке"></a><br><sub>Сгруппированные уведомления в шторке</sub></td>
<td align="center" valign="top"><a href="screenshots/release-1.0/thumbs/push-photo-notification.jpg"><img src="screenshots/release-1.0/thumbs/push-photo-notification.jpg" width="220" alt="Уведомление с кадром камеры"></a><br><sub>Уведомление с кадром камеры</sub></td>
<td align="center" valign="top"><a href="screenshots/release-1.0/thumbs/incoming-push-list.jpg"><img src="screenshots/release-1.0/thumbs/incoming-push-list.jpg" width="220" alt="«Пришедшие уведомления» при открытии приложения"></a><br><sub>«Пришедшие уведомления» при открытии приложения</sub></td>
<td align="center" valign="top"><a href="screenshots/release-1.0/thumbs/dashboard-camera.jpg"><img src="screenshots/release-1.0/thumbs/dashboard-camera.jpg" width="220" alt="Дашборд с плиткой камеры"></a><br><sub>Дашборд с плиткой камеры</sub></td>
</tr>
<tr>
<td align="center" valign="top"><a href="screenshots/release-1.0/thumbs/camera-fullscreen.jpg"><img src="screenshots/release-1.0/thumbs/camera-fullscreen.jpg" width="220" alt="Полный экран: живой поток WebRTC, зум, ⛶"></a><br><sub>Полный экран: живой поток WebRTC, зум, ⛶</sub></td>
<td align="center" valign="top"><a href="screenshots/release-1.0/thumbs/camera-immersive.jpg"><img src="screenshots/release-1.0/thumbs/camera-immersive.jpg" width="220" alt="Режим ⛶ — без заголовка и системных панелей"></a><br><sub>Режим ⛶ — без заголовка и системных панелей</sub></td>
<td align="center" valign="top"><a href="screenshots/release-1.0/thumbs/push-agent-update.jpg"><img src="screenshots/release-1.0/thumbs/push-agent-update.jpg" width="220" alt="Настройки push: обновление агента на HOMEd"></a><br><sub>Настройки push: обновление агента на HOMEd</sub></td>
</tr>
</table>

## Установка

- APK: **HAMSTERd-1.0.apk** (Android 6.0+, ~13.5 МБ)
- Сервис на HOMEd: обновить через приложение (кнопка «Переустановить push-агент на homed»)
  или пакетом под свою архитектуру — пакеты в `push-agent/` репозитория.

## Документация

Инструкции — в [Wiki](https://github.com/Securond/hamsterd-android/wiki):
«Пуш-уведомления», «Пуш с фото камеры», «Установка push-сервиса на HOMEd», «Камеры в дашбордах».
