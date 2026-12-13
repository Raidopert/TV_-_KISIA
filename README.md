# Видеопросмотр Шоу Екатерины Леопольдовны (KISIA-TV)

Android TV приложение для домашнего просмотра:
IPTV-каналы, онлайн-шоу (Rutube), поиск торрентов (rutor.is) и стриминг через TorrServer.

## Возможности

- **IPTV-каналы**: СТС, ТНТ, ТНТ4, СТС Kids, ТНТ HD (HLS)
- **Онлайн-шоу**: поиск и просмотр через Rutube API (прямой HLS без рекламы)
- **Поиск торрентов**: rutor.is (RuTor) через встроенный LeoSearch-прокси
- **TorrServer-стриминг**: торренты играются сразу, без полной загрузки, перемотка работает
- **Свой плеер**: перемотка (ползунок + кнопки +5/+10/+30 мин), пауза, скорость ±0.25, звук, автосворачивание панели через 4 сек
- **Дизайн**: леопардовые пятна на фиолетовом фоне
- **D-pad навигация**: стрелки, OK, BACK, PLAY/PAUSE, REW/FF пульта ТВ

## Установка APK

1. Скачайте `kisia-tv.apk` из репозитория
2. На ТВ: Настройки → Безопасность → Разрешить «неизвестные источники»
3. Установите APK файловым менеджером (например, X-plore)
4. Для торрентов: установите [TorrServe](https://play.google.com/store/apps/details?id=kashanov.torserve) на ТВ (или TorrServer на любом устройстве той же сети, порт 8090)

## Сборка из исходников

Проект собирается без Gradle — ручная сборка build-tools (aapt2 + ecj + d8 + apksigner):

```bash
# требуется: build-tools r34, platform-34 (android.jar), ecj.jar
bash scripts/build_kisia_apk.sh
```

Структура:

- `src/com/kisia/tv/MainActivity.java` — WebView-оболочка, D-pad → клавиатурные события
- `src/com/kisia/tv/LeoSearchServer.java` — встроенный HTTP-сервер и прокси (порт search.js)
- `assets/web/index.html` — само приложение: IPTV + поиск + плеер
- `AndroidManifest.xml` — LEANBACK_LAUNCHER, cleartext для HLS-потоков

## Как это работает

WebView грузит приложение со встроенного сервера `http://127.0.0.1:<port>/`.
Сервер раздаёт статику и API:
- `/api/torrents` — парсит rutor.is, отдаёт magnet + сиды
- `/api/rutube/search|stream` — поиск и HLS Rutube (с подстановкой Referer)
- `/api/hls?url=` — HLS-прокси: переписывает m3u8-манифесты на себя (сегменты байтами)
- `/torr/*` — ретрансляция на TorrServer (тот же origin → нет CORS)

Лицензия: домашнее использование. RuTor/Rutube — внешние сервисы, не входящие в приложение.
