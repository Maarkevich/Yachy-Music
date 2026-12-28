# Интеграция Яндекс Музыки в Yachy Music

Документ описывает архитектуру, протокол авторизации, получение аудиопотоков, модель безопасности и пользовательские сценарии модуля `:modules:yandexmusic`.

---

## 1. Общая архитектура

Яндекс Музыка реализована как **встроенный доверенный модуль** (`:modules:yandexmusic`, `ModuleOrigin.BuiltIn`) поверх официального контракта `:modules:api` (`MODULE_API_VERSION = 4`).

`YandexMusicModule` реализует четыре интерфейса:
- `SourceModule` — разрешение аудиопотоков для Media3 / ExoPlayer (`resolve`, `diagnose`, `resolveExactTrack`).
- `ServiceIntegrationModule` — аккаунтная интеграция (`profile`, `playlists`, `playlistTracks`, `savedAlbums`, `albumTracks`, `search`, `personalizedShelves`, `categories`, `recommendations`, `resolveLink`, `shareUrlFor`, `matchTrackLink`, двухсторонние лайки и плейлисты).
- `LyricsModule` — загрузка синхронизированных (LRC) и текстовых лирик с серверов Яндекс Музыки.
- `ModuleIdentity` — категория `integrations` и бейджи (`Yandex Plus`, `My Wave`, `Lyrics`).

### Внутренняя структура модуля (`com.mochyy.mochymusic.module.yandexmusic`)

| Класс | Ответственность |
|---|---|
| `YandexMusicModule` | Главный фасад (провайдер), жизненный цикл, выбор качества, делегирование в репозитории |
| `YandexAuthManager` | OAuth 2.0 Device Flow (`requestDeviceCode`, `pollDeviceToken`, `refreshAccessToken`), хранение сессии через `ModuleHost.storage` |
| `YandexApiClient` | HTTP-клиент над `ModuleHost.http()` (OkHttp Mochy с прокси и DNS), автообновление токена, разбор JSON-сущностей, подписи MD5 и HMAC-SHA256 |
| `YandexAccountRepository` | Запрос `/account/status`, определение `uid`, логина, имени, аватара и статуса подписки Яндекс Плюс |
| `YandexSearchRepository` | Поиск (`/search`) по трекам, исполнителям, альбомам, плейлистам и подсказки (`/search/suggest`) |
| `YandexPlaylistRepository` | Понравившиеся треки, плейлисты, сохранённые альбомы, лайкнутые исполнители, создание/переименование/изменение плейлистов, лайки |
| `YandexCatalogRepository` | Страницы альбомов (`/albums/{id}/with-tracks`), исполнителей (`/artists/{id}/brief-info`), плейлистов, «Моя волна», «Плейлист дня», чарты, новинки, жанры |
| `YandexRadioRepository` | Rotor («Моя волна» `user:onyourwave`, радио по треку `track:{id}` и исполнителю `artist:{id}`), хранение `batchId` |
| `YandexStreamResolver` | Разрешение прямых аудиопотоков (`/get-file-info` с `transports=raw` и `/tracks/{id}/download-info` -> XML -> MD5-подпись) |
| `YandexPlaybackReporter` | Отправка `/play-audio` и Rotor feedback (`radioStarted`, `trackStarted`, `trackFinished`, `skip`) только с подтверждением ответа сервера |
| `YandexLyricsProvider` | Загрузка текстов песен (`/tracks/{id}/lyrics`) в форматах LRC и TEXT |
| `YandexImageProvider` | Преобразование шаблонов обложек (`%%`) и аватаров Яндекс ID в HTTPS URL |

---

## 2. Авторизация Яндекс ID и безопасность

### OAuth 2.0 Device Flow (приоритетный сценарий)

1. Пользователь открывает **Настройки → Интеграции → Яндекс Музыка** и нажимает **«Войти через Яндекс ID»**.
2. `YandexAuthManager.requestDeviceCode()` отправляет `POST https://oauth.yandex.ru/device/code` и получает `device_code`, `user_code`, `verification_url` (`https://ya.ru/device`), `interval`, `expires_in`.
3. Интерфейс отображает одноразовый код с кнопкой копирования и открывает страницу подтверждения в системном браузере. **Пароль Яндекса никогда не вводится в Yachy Music.**
4. Приложение в фоне опрашивает `POST https://oauth.yandex.ru/token` (`grant_type=device_code`) с учётом `interval` и `slow_down`, обрабатывая `authorization_pending`, `expired_token`, `access_denied`.
5. После получения `access_token` (и `refresh_token`, если выдан) выполняется `GET /account/status` для проверки аккаунта и статуса подписки **Яндекс Плюс**.

### Защита токенов

- Все поля сессии (`ym_access_token`, `ym_refresh_token`, `ym_expires_at`, `ym_uid`, `ym_login` и др.) сохраняются исключительно в `ModuleHost.storage`.
- `ModuleRegistry` шифрует каждую запись через `SecretVault` (**AES-256-GCM** с уникальным DEK, обёрнутым ключом в **Android Keystore**, и доменным подключом `module:yandexmusic`).
- Токены никогда не выводятся в `Timber` / `Logcat`, не попадают в открытые `SharedPreferences`, не отправляются на сторонние серверы и не коммитятся в Git.
- Выход из аккаунта (`signOut()`) полностью очищает локальную сессию и кэши потоков/радио.
- Песочница сторонних `.mochypck` (`PackSandboxService` с `isolatedProcess="true"`) не ослаблена; `yandexmusic` защищён в `BuiltInIds` от подмены community-пакетами.

---

## 3. Аудиопотоки, Media3 / ExoPlayer и ограничения

### Цепочка воспроизведения

1. Треки из Яндекс Музыки получают идентификатор `svc:yandexmusic:<trackId>` и попадают в общую очередь `MusicService` (общий плеер, уведомление, фоновый сервис, гарнитура, эквалайзер и Audio Lab).
2. В `MusicService.routeStream()` треки с префиксом `svc:yandexmusic:` направляются напрямую в `SourceModules.exact()` -> `YandexMusicModule.resolveExactTrack()` без лишнего сопоставления через YouTube.
3. Также `YandexMusicModule` участвует в общем порядке аудиопровайдеров (`SourceModules.order`) и может подхватывать треки из других источников при включении.
4. `YandexStreamResolver` запрашивает свежую ссылку непосредственно перед воспроизведением (поскольку XML-ссылки `download-info` действуют около 60 секунд):
   - При наличии подписки **Яндекс Плюс** и выборе качества `Auto` или `Lossless` сначала запрашивается `/get-file-info` строго с параметром `transports=raw` (без обхода шифрования `encraw` и DRM). В плеере отображается фактический кодек и битрейт, подтверждённый сервером.
   - Основной и резервный путь: `/tracks/{trackId}/download-info` -> выбор не-превью варианта (320 / 192 kbps MP3/AAC) -> загрузка XML -> расчёт `MD5(salt + path[1..] + s)` -> прямой прогрессивный HTTPS URL `https://{host}/get-mp3/{sign}/{ts}{path}`.
5. Поток открывается через `ModuleStreamFactory` (OkHttp + `ResolvingDataSource`) в Media3 / ExoPlayer.
6. **Ограничение v1**: постоянное скачивание защищённых треков Яндекс Музыки отключено (`isUsableForDownload("yandexmusic") == false`). Обход DRM, ограничений подписки и защит сервиса не выполняется.

---

## 4. Интеграция в интерфейс и навигацию

- **Настройки → Интеграции**: добавлен отдельный пункт «Яндекс Музыка» с отображением статуса входа и подписки Яндекс Плюс.
- **Экран управления Яндекс Музыкой**: вход по Яндекс ID Device Flow, карточка аккаунта и статуса Плюс, синхронизация, вкладки «Плейлисты» (включая «Мне нравится»), «Альбомы», вставка и импорт ссылок `music.yandex.ru` / `music.yandex.com`.
- **Поиск**: при выборе Яндекс Музыки в поиске отображаются треки, исполнители, альбомы и плейлисты; нажатие на трек запускает его в общем плеере, нажатие на исполнителя / альбом / плейлист открывает нативные экраны Mochy (`ArtistScreen`, `AlbumScreen`, `OnlinePlaylistScreen`) через маршрутизацию префиксов `ym_artist:`, `ym_album:`, `ym_playlist:` в `CatalogBackend`.
- **Главная («Для вас») и Радио**: полки «Моя волна», «Собрано для вас» (Плейлист дня и подборки), «Чарт Яндекс Музыки», «Новые релизы», а также запуск радио «Моя волна» / по треку / по исполнителю с отправкой подтверждённых событий прослушивания.
