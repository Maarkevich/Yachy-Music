# Yachy Music — Аудит архитектуры Mochy Music и план интеграции Яндекс Музыки

Дата аудита: 2026-12-28  
Базовый репозиторий: `realidkroo/Mochy-Music` (`main` @ `22988d9c`, версия `10.5.0 build#1327`, `MODULE_API_VERSION = 4`)  
Форк: `Maarkevich/Yachy-Music` (ветка `feature/yandex-music-integration`)

---

## 1. Обзор актуальной BYOS-архитектуры Mochy Music

Mochy Music v10.5.0 использует модульную архитектуру **BYOS (Bring Your Own Source)** с графом маршрутизации (`AppGraph` / `RoutePublisher`), в которой ядро приложения (`:app`) не хардкодит проприетарные музыкальные бэкенды, а работает через стабильные контракты модуля `:modules:api`.

### 1.1. Структура Gradle-модулей

- `:app` — Android-приложение (Jetpack Compose, Material 3, Hilt 2.60.1, Media3 1.7.1, Room v51, Ktor 3.6.0, OkHttp, Coil 3, NDK 27 / CMake 3.22.1 для AudioPass и Store Guard).
- `:modules:api` — чистый Kotlin/JVM-контракт (`MODULE_API_VERSION = 4`) без Android-зависимостей:
  - `MochyModule` — базовый интерфейс (метаданные `ModuleInfo`, `adds: Set<ModuleFeature>`, `attach(host: ModuleHost)`, аккаунт и выбор опций `choices`).
  - `SourceModule` — поставщик аудиопотоков (`resolve(track, picks)` / `diagnose(...)` -> `SourceStream`).
  - `CatalogModule` — полнофункциональный бэкенд каталога (`home`, `explore`, `charts`, `search`, `artist`, `album`, `playlist`, `next`, `resolveAudioStream`, `accountInfo`, `library`, `playbackTracking`).
  - `ServiceIntegrationModule` — аккаунтная интеграция музыкального сервиса (`playlists`, `playlistTracks`, `savedAlbums`, `albumTracks`, `listeningHistory`, `search`, `personalizedShelves`, `categories`, `recommendations`, `topStats`, `resolveLink`, `matchTrackLink`, двухсторонняя запись `setTrackLiked` / `createServicePlaylist` / `renameServicePlaylist` / `addTracksToPlaylist` / `removeTracksFromPlaylist`).
  - `LyricsModule` / `MultiLyricsModule`, `MetadataModule` / `ExtendedMetadataModule`, `CoverModule`, `CanvasModule`, `LookModule`, `CrossmixModule`.
- `:modules:bridge` — кросс-класслоадерный JSON/RPC-мост (`ModuleBridge`, `BridgedModule`, `ModuleSide`, `Wire.kt`), изолирующий ABI между `:app` и внешними `.mochypck`-пакетами.
- `:modules:pack` — бинарный формат и CLI для сборки/проверки `.mochypck` (`MochyPackCodec`, `PackCapabilities`, `PackCli`).
- Встроенные модули, компилируемые напрямую в `:app`:
  - `:modules:monochrome` (`MonochromeModule` — `SourceModule`, `ServerListModule`)
  - `:modules:jiosaavn` (`JioSaavnModule` — `SourceModule`)
- Отдельные `.mochypck`-пакеты (не вкомпилированы в `:app`):
  - `:modules:applemusic` + `:modules:applemusic-pack`
  - `:modules:spotify` + `:modules:spotify-pack`
  - `:modules:navidrome` + `:modules:navidrome-pack`
- Предустановленный пакет в `app/src/main/assets/packs/mochy-essentials.mochypck` (YouTube Music `CatalogModule`, лирика, обложки, canvas) устанавливается автоматически на первом запуске через `PreinstalledPacks.due()`.

### 1.2. Регистрация провайдеров и граф маршрутизации

1. `ModuleRegistry` (`app/.../modules/ModuleRegistry.kt`) — `@Singleton`, единый реестр всех модулей:
   - В `load()` создаёт встроенные модули `builtIn` (`ModuleOrigin.BuiltIn`) и загружает `.mochypck`, внешние APK, код-зипы и веб-модули.
   - `BuiltInIds` защищает идентификаторы встроенных модулей от подмены community-пакетами и непроверенными скриптами.
   - Каждому модулю выдаётся изолированный `ModuleHost` (`hostFor(module, origin)`).
2. `RoutePublisher.publish(list, plan)` (`app/.../modules/graph/RoutePublisher.kt`) при каждом `ModuleRegistry.refresh()` публикует активные модули в синглтон-шлюзы:
   - `CatalogBackend.setActive(...)` — активный `CatalogModule`.
   - `ServiceIntegrationBackend.setModules(...)` — все включённые `ServiceIntegrationModule`.
   - `LyricsProviderRegistry.setModuleProviders(...)` — провайдеры текстов песен.
   - `CoverBackend`, `CanvasBackend`, `ExtendedMetadataBackend`, `ModuleMetadata`.
3. `SourceModules` (`app/.../modules/SourceModules.kt`) управляет порядком аудиопровайдеров (`provider_order` / `download_order`), конкурентным поиском лучшего потока (`walk` / `firstPlayable`) и прямым поиском/воспроизведением по ID (`ProviderCatalog` / `exact()`).

### 1.3. Передача аудиопотоков в Media3 / ExoPlayer и фоновый плеер

Воспроизведение в `MusicService` (`MediaLibraryService`, `foregroundServiceType="mediaPlayback"`) проходит два этапа:
1. **Этап 1 (`DynamicResolvingMediaSource` + `MusicService.routeStream`)**:
   - Для каждого `MediaItem` вызывается `routeStream(mediaId)`.
   - Проверяется `OfflineMode`, `AppRoutes.isLive(Slot.Stream)`, принудительный провайдер (`forcedRoutes`), точный ID провайдера (`ProviderCatalog.prefix` или прямой ID сервиса), затем перебирается `sourceModules.order` через `sourceModules.route(track, skip)`.
   - Если `SourceModule` вернул `ResolveResult.Found(SourceStream)`, `MusicService.moduleStream()` создаёт `CustomStreamResult` с `streamUrl`, форматом (`Progressive` / `Hls` / `Dash`), уникальным `cacheKey` (`ModuleCacheKeyPrefix + "$providerId|$variant|$mediaId"`), HTTP-заголовками и (для ограниченных/встроенных источников) `ModuleStreamFactory` (OkHttp + `ResolvingDataSource` + `CacheDataSource`).
2. **Этап 2 (`ResolvingDataSource` + `CacheDataSource` + `ExoPlayer`)**:
   - Для каталога (`CatalogBackend`) используется кэш `songUrlCache` с учётом `expiresAtMs`, затем `downloadCache` -> `playerCache` -> `OkHttpDataSource`.
   - При ошибке воспроизведения `MusicService.forceFallBack()` помечает провайдера в `failedSources[mediaId]` и переключается на следующий доступный источник.
   - Фоновая работа, системное уведомление и кнопки гарнитуры обслуживаются через `MediaLibrarySession`, `MediaLibrarySessionCallback` и `PlayerCard` (`NOTIFICATION_ID = 888`).

### 1.4. Модель безопасности, BYOS-песочница и хранение сессий

- **Community `.mochypck` и непроверенный код** запускаются строго в изолированном процессе `:pack_sandbox` (`android:isolatedProcess="true"`) без файловой системы, без Keystore и без собственных сокетов; весь HTTP-трафик фильтруется через `ModuleTraffic` (белый список доменов) и `ModuleUrlGuard` (защита от SSRF, запрет локальных адресов, удаление auth-заголовков при кросс-доменных редиректах).
- **Шифрование секретов (`SecretVault`)**:
  - При старте `App.onCreate()` инициализирует `SecretVault` (`noBackupFilesDir/.vault_k`).
  - Случайный 256-битный master DEK оборачивается ключом `AES-256-GCM` в `AndroidKeyStore`.
  - Для каждого модуля выводится отдельный подключ через `HMAC-SHA256(DEK, "mochy-vault-v2:module:<safeId>")`, шифрование `AES/GCM/NoPadding` с AAD.
  - Таким образом, `ModuleHost.storage` автоматически использует Android Keystore и зашифрованное хранилище, а `ModuleHost.log()` автоматически маскирует секреты через `SecretGuard.redact()`.
- **Вывод для Яндекс Музыки**: интеграция с OAuth-токеном Яндекса **должна быть встроенным доверенным модулем** (`:modules:yandexmusic`, `ModuleOrigin.BuiltIn`, зарегистрированным в `BuiltInIds`), компилируемым в `:app`. Это обеспечивает работу в доверенном контексте без ослабления песочницы community packs и даёт автоматическое шифрование токенов в `SecretVault`.

---

## 2. Исследование Яндекс Музыки API и существующих SDK

Проанализированы источники из ТЗ:

| Источник | Язык | Актуальность | Лицензия | Вывод |
|---|---|---|---|---|
| `MarshalX/yandex-music-api` + `yandex-music.readthedocs.io` | Python | Активно поддерживается (обновления декабрь 2026) | LGPL-3.0 | **Основной эталонный справочник протокола** (актуальные эндпоинты `device/code`, `/get-file-info`, `/tracks/{id}/download-info`, `/tracks/{id}/lyrics`, `/play-audio`, `/rotor/*`). |
| `Yellastro2/YaMusicSDK` | Kotlin | Обновлён ноябрь 2026 | **Отсутствует (`null`)** | Без явной open-source лицензии (All Rights Reserved) — **нельзя подключать как зависимость или копировать код** в GPL-3.0 проект. |
| `BadKiko/YandexMusicKAPI` | Kotlin (Android) | Обновлён март 2025 | **Отсутствует (`null`)** | Без лицензии и менее актуальный — **не подключать**. |
| Официальная документация Яндекс OAuth | HTTP / OAuth 2.0 | Актуальна | — | Поддерживает OAuth 2.0 Device Flow (`https://oauth.yandex.ru/device/code` -> `https://oauth.yandex.ru/token`). |

### 2.1. Решение по реализации клиента

Написать **собственный чистый Kotlin-модуль** `:modules:yandexmusic` на базе контрактов `:modules:api`, `ModuleHost.http()` (маршрутизируется через OkHttp-клиент Mochy с поддержкой прокси и DNS) и `kotlinx.serialization-json` (уже используется во всех модулях Mochy). Никаких нестабильных или нелицензированных сторонних библиотек.

### 2.2. Проверенные эндпоинты и механика API Яндекс Музыки

1. **Авторизация (OAuth 2.0 Device Flow — без ввода пароля в приложении)**:
   - `POST https://oauth.yandex.ru/device/code` (`application/x-www-form-urlencoded`: `client_id`, `device_id`, `device_name`) -> `{ device_code, user_code, verification_url, interval, expires_in }`.
   - Пользователь открывает `verification_url` (например, `https://ya.ru/device`) в системном браузере, подтверждает вход через свой Яндекс ID и вводит `user_code`.
   - Приложение опрашивает `POST https://oauth.yandex.ru/token` (`grant_type=device_code`, `code=<device_code>`, `client_id`, `client_secret`) до получения `access_token` (и `refresh_token`, если выдан) либо до истечения / отмены.
   - Обновление токена (при наличии `refresh_token`): `POST https://oauth.yandex.ru/token` (`grant_type=refresh_token`, `refresh_token`, `client_id`, `client_secret`).
   - Все запросы к `https://api.music.yandex.net` передают заголовки:
     - `Authorization: OAuth <access_token>`
     - `X-Yandex-Music-Client: YandexMusicAndroid/24023621` (или `YandexMusicDesktopAppWindows/5.95.0` для `/get-file-info`)
     - `Accept-Language: ru`
2. **Аккаунт и подписка Яндекс Плюс**:
   - `GET /account/status` -> `account.uid`, `account.login`, `account.displayName`, `account.fullName`, `plus.hasPlus`, `subscription.autoRenewable`, `subscription.nonAutoRenewableRemainder`.
3. **Поиск**:
   - `GET /search?text={q}&type=all|track|album|artist|playlist&page={p}&nocorrect=false`
   - `GET /search/suggest?part={q}`
4. **Библиотека и сущности**:
   - Понравившиеся треки: `GET /users/{uid}/likes/tracks` + пакетная загрузка метаданных `POST /tracks` (`track-ids=...&with-positions=true`).
   - Лайк / дизлайк трека: `POST /users/{uid}/likes/tracks/add-multiple`, `POST /users/{uid}/likes/tracks/remove`.
   - Плейлисты пользователя: `GET /users/{uid}/playlists/list`, детали: `GET /users/{uid}/playlists/{kind}`, создание/переименование/редактирование: `/users/{uid}/playlists/create`, `/name`, `/change`.
   - Сохранённые альбомы и исполнители: `GET /users/{uid}/likes/albums`, `GET /users/{uid}/likes/artists`.
   - Страница альбома: `GET /albums/{albumId}/with-tracks`.
   - Страница исполнителя: `GET /artists/{artistId}/brief-info`, `/tracks`, `/direct-albums`.
   - Главная / рекомендации / чарты / новинки: `GET /landing3?blocks=...`, `GET /landing3/chart`, `GET /landing3/new-releases`, `GET /feed`, `GET /genres`.
5. **Получение аудиопотоков (ключевой узел)**:
   - **Основной путь (`/tracks/{trackId}/download-info`)**:
     - Возвращает массив вариантов (`codec`: `mp3`/`aac`, `bitrateInKbps`: `320`/`192`/`128`, `preview`, `downloadInfoUrl`).
     - Выбирается подходящий неподпревьюшный вариант согласно настройке качества (`auto` / `hq` / `nq`).
     - По `downloadInfoUrl` запрашивается XML (живёт ~60 секунд — **всегда запрашивается свежим непосредственно перед стартом потока**).
     - Из `<host>`, `<path>`, `<ts>`, `<s>` вычисляется `sign = MD5("XGRlBW9FXlekgbPrRHuSiA" + path.substring(1) + s)` и формируется прямой прогрессивный HTTPS URL `https://{host}/get-mp3/{sign}/{ts}{path}`.
   - **Расширенный путь с поддержкой FLAC/AAC/MP3 (`/get-file-info`)** (опционально для аккаунтов с Яндекс Плюс при выбранном качестве Lossless / Auto):
     - Подписывается `HMAC-SHA256` с `ts`, `trackId`, `quality`, `codecs`, `transports=raw`.
     - Если сервер возвращает валидный `raw` URL и фактический `codec` / `bitrate`, модуль **честно** сообщает фактический кодек и битрейт, полученный от сервера (никогда не заявляя FLAC без подтверждения в ответе). При ошибке или отсутствии `raw`-транспорта происходит автоматический откат на `/tracks/{trackId}/download-info`.
   - Обход DRM (`encraw` и др.) и постоянное кэширование защищённого контента **не реализуются**.
6. **Тексты песен**:
   - `GET /tracks/{trackId}/lyrics?format=LRC&timeStamp={ts}&sign={hmac}` -> скачивание LRC по `downloadUrl` (fallback на `TEXT`).
7. **«Моя волна» (Rotor) и отправка событий прослушивания**:
   - Получение треков волны: `GET /rotor/station/{station}/tracks?settings2=true&queue={lastTrackId}` (по умолчанию `user:onyourwave`, а также `artist:{id}`, `track:{id}`).
   - Отправка событий волны: `POST /rotor/station/{station}/feedback?batch-id={batchId}` (`radioStarted`, `trackStarted`, `trackFinished`, `skip`, `like`, `dislike`). Успех подтверждается только по HTTP 2xx.
   - Отправка события прослушивания: `POST /play-audio` (успех только при ответе `"ok"`).

---

## 3. Архитектура модуля `:modules:yandexmusic`

Расположение: `modules/yandexmusic/` (подключён в `settings.gradle.kts` и `app/build.gradle.kts` как встроенный доверенный модуль).

Пакет: `com.mochyy.mochymusic.module.yandexmusic`

### Компоненты

1. **`YandexMusicModule`** (внешний фасад / `YandexMusicProvider`, реализует `SourceModule`, `ServiceIntegrationModule`, `LyricsModule`, `ModuleIdentity`):
   - `info.id = ServiceIds.YANDEX_MUSIC` (`"yandexmusic"`), `name = "Yandex Music"`.
   - `adds = setOf(ModuleFeature.AudioSource, ModuleFeature.Integration, ModuleFeature.Lyrics)`.
   - `choices`: выбор качества потока (`auto`, `hq_320`, `nq_192`, `lossless_if_available`).
   - Делегирует работу специализированным компонентам ниже.
2. **`YandexAuthManager`**:
   - OAuth 2.0 Device Flow (`startDeviceAuth()`, `pollDeviceToken()`, `refreshAccessToken()`).
   - Поддержка ручной отмены, обработки `authorization_pending`, `expired_token`, `access_denied`.
   - Безопасное хранение `access_token`, `refresh_token`, `expires_at`, `uid`, `login`, `display_name`, `has_plus` через `ModuleHost.storage` (шифруется `SecretVault` / Android Keystore).
   - Строгий запрет на логирование токенов.
3. **`YandexApiClient`**:
   - Обёртка над `ModuleHost.http()` с автоматическим добавлением заголовков (`Authorization: OAuth ...`, `X-Yandex-Music-Client`, `Accept-Language: ru`).
   - Разбор стандартной обёртки `{ "result": ..., "error": ... }`, обработка HTTP 401/403 (автоматическая пометка сессии как истёкшей или попытка refresh), 429, сетевых таймаутов.
   - Утилиты подписи (`HMAC-SHA256`, `MD5`).
4. **`YandexImageProvider`**:
   - Преобразование шаблонов `coverUri` / `ogImage` (`avatars.yandex.net/get-music-content/.../%%`) в валидные HTTPS URL нужного размера (`400x400`, `600x600`, `1000x1000`).
5. **`YandexAccountRepository`**:
   - `/account/status`, определение `uid`, имени пользователя, email/логина, статуса подписки **Яндекс Плюс** (`hasPlus`, `planLabel`).
6. **`YandexCatalogRepository`**:
   - Загрузка полных данных треков (`POST /tracks`), страниц альбомов (`GET /albums/{id}/with-tracks`), страниц исполнителей (`GET /artists/{id}/brief-info`, `/tracks`, `/direct-albums`), главных полок (`landing3`, `feed`, `chart`, `new-releases`, `genres`).
   - Конвертация в модели `CatalogModels` (`AlbumPage`, `ArtistPage`, `PlaylistPage`, `SongItem` с ID `svc:yandexmusic:<trackId>`) для открытия нативных экранов Mochy!
7. **`YandexSearchRepository`**:
   - Поиск треков, альбомов, исполнителей, плейлистов (`GET /search`) и подсказки (`GET /search/suggest`).
8. **`YandexPlaylistRepository`**:
   - Лайкнутые треки (`GET /users/{uid}/likes/tracks`), сохранённые альбомы (`likes/albums`), исполнители (`likes/artists`), пользовательские плейлисты (`playlists/list`, `playlists/{kind}`), двухсторонняя синхронизация лайков и плейлистов.
9. **`YandexRadioRepository`**:
   - «Моя волна» (`user:onyourwave`) и станции по треку/исполнителю (`track:{id}`, `artist:{id}`), хранение активного `batchId` и отправка Rotor feedback (`radioStarted`, `trackStarted`, `trackFinished`, `skip`).
10. **`YandexStreamResolver`**:
    - Прямое разрешение аудиопотока по точному `yandexTrackId` (из `svc:yandexmusic:<id>` или `ProviderCatalog`) и поиск + ранжирование через `TrackMatcher.ranked` для треков из других источников.
    - Поддержка `/get-file-info` (с проверкой фактического кодека и `raw`-транспорта) и `/tracks/{id}/download-info` (XML -> MD5-подпись -> прямой URL).
    - Обработка недоступных треков (`available == false` / отсутствие потоков) и истёкших ссылок.
11. **`YandexPlaybackReporter`**:
    - Отправка `POST /play-audio` и Rotor feedback с проверкой подтверждения сервера (`result == "ok"` / HTTP 2xx).
12. **`YandexLyricsProvider`**:
    - Загрузка синхронизированных LRC и обычных текстов песен через `/tracks/{id}/lyrics`.

---

## 4. Точки интеграции в `:app`

1. **`modules/api/.../ServiceIntegration.kt`**: добавить `ServiceIds.YANDEX_MUSIC = "yandexmusic"`.
2. **`settings.gradle.kts` и `app/build.gradle.kts`**: подключить `:modules:yandexmusic`.
3. **`ModuleRegistry.kt`**: добавить `YandexMusicModule()` в `builtIn` и `BuiltInIds`; включить по умолчанию для Yachy Music.
4. **`SourceModules.kt`**:
   - Добавить `ServiceIds.YANDEX_MUSIC` в `KnownOrder` (приоритет при авторизации).
   - Поддержать прямой поиск (`searchable()`, `searchRows()`) и прямое разрешение точного ID (`exact()`, включая `svc:yandexmusic:<id>`).
5. **`MusicService.kt`**:
   - Прямое разрешение треков с префиксом `svc:yandexmusic:` через `YandexMusicModule` (минуя лишний поиск по YouTube!).
   - Передача событий старта/завершения/пропуска трека в `YandexMusicModule.reportPlayback(...)` для реальных треков Яндекс Музыки и «Моей волны».
   - Гарантия прохождения потоков Яндекс Музыки через `ModuleStreamFactory` (с корректными заголовками и без конфликта кэша, при этом запрет на постоянное скачивание защищённых треков в v1: `isUsableForDownload` возвращает `false` для `yandexmusic` согласно п. 8 ТЗ).
6. **`CatalogBackend.kt`**:
   - Маршрутизация ID с префиксами `ym_album:`, `ym_artist:`, `ym_playlist:` напрямую в `YandexMusicModule`, благодаря чему открытие альбома, страницы исполнителя и плейлиста Яндекс Музыки использует **родные экраны Mochy** (`AlbumScreen`, `ArtistScreen`, `OnlinePlaylistScreen`).
7. **`OnlineSearchResult.kt` & `OnlineSearchViewModel.kt` & `OnlineSearchSuggestionViewModel.kt`**:
   - Полноценный поиск по Яндекс Музыке (треки, исполнители, альбомы, плейлисты).
   - Нажатие на исполнителя/альбом/плейлист Яндекс Музыки открывает соответствующие нативные страницы (`artist/ym_artist:...`, `album/ym_album:...`, `online_playlist/ym_playlist:...`).
   - Воспроизведение трека из поиска запускает его напрямую в общем плеере Mochy.
8. **`ServiceHomeProvider.kt`, `ServiceIntegrationViewModel.kt`, `ServiceSyncEngine.kt`, `QueueRecommendations.kt`, `LinkImporter.kt`**:
   - Полки «Моя волна», «Плейлист дня», «Новые релизы», «Чарты», радио на базе Rotor, поддержка ссылок `music.yandex.ru` / `music.yandex.com`, синхронизация лайков/плейлистов.
9. **UI авторизации и настроек (`IntegrationsScreen.kt`, `IntegrationManageScreen.kt`, `yandex/YandexSignIn.kt`, `ModulesViewModel.kt`)**:
   - Выделенный пункт **Яндекс Музыка** прямо на экране «Интеграции» (и в «Музыкальные аккаунты» / App Manager / Модули).
   - Векторная иконка `provider_yandex_music.xml` (аккуратный значок, не копирующий товарный знак Яндекса дословно).
   - Экран входа через OAuth Device Flow (кнопка «Войти через Яндекс ID», отображение одноразового кода, кнопка копирования и открытия браузера, индикатор ожидания подтверждения, статус Яндекс Плюс, кнопка выхода).
10. **Брендинг Yachy Music и локализация (`values/` + `values-ru/`)**:
    - Название приложения `Yachy Music`, обновлённый About-экран с дисклеймером и полным сохранением всех кредитов Mochy / ViviMusic / Metrolist (в соответствии с `AGENTS.md`).
    - Новый адаптивный launcher icon / splash / `fastlane/` / `NOTICE` / `README.md` (RU + EN) / `app/build.gradle.kts` и `App.kt` header credits.
    - Полная русская локализация всех новых строк в `values-ru/`.

---

## 5. Риски и ограничения

1. **Короткий срок жизни аудиоссылок Яндекса (~60 секунд для XML `download-info`)**:
   - Решение: никогда не кэшировать URL потока надолго; при старте/повторе воспроизведения или при HTTP 403/410 всегда запрашивать свежую ссылку в `YandexStreamResolver`.
2. **Ограничения подписки и доступности треков**:
   - Без активного Яндекс Плюс API может возвращать только 30-секундные превью или отказывать в потоке; UI явно отображает статус подписки (`Яндекс Плюс активен` / `Без Яндекс Плюс`), а плеер корректно обрабатывает недоступные треки без краша.
3. **Изменение `applicationId` (`com.mochy.mochymusic` -> `com.maarkevich.yachymusic`)**:
   - Согласно `AGENTS.md` и п. 10 ТЗ, `applicationId` нельзя менять молча без отдельного подтверждения пользователя. Кроме того, в `app/src/main/cpp/store_guard.cpp` и `shortcuts.xml` есть зашитые проверки на `com.mochy.mochymusic`. В первой сборке `applicationId` оставлен без изменений, а точный план миграции на `com.maarkevich.yachymusic` вынесен на подтверждение пользователя в итоговом отчёте.
4. **Невозможность автоматического E2E-теста с реальным токеном Яндекса**:
   - В репозитории и CI запрещено хранить пользовательские токены; автоматические JVM unit-тесты проверяют OAuth Device Flow, парсинг API, подписи MD5/HMAC-SHA256, `download-info`, `/get-file-info`, поиск, плейлисты и Rotor на фикстурах, а ручной тест входа и реального воспроизведения фиксируется в `docs/TEST_REPORT.md`.

---

## 6. План тестирования

1. Unit-тесты `:modules:yandexmusic:test`: OAuth Device Flow (pending -> token, expired, denied, refresh), парсинг `/account/status` (с Плюсом и без), поиск (треки/альбомы/артисты/плейлисты), XML + MD5-подпись `download-info`, HMAC-SHA256 `/get-file-info` и `/lyrics`, Rotor feedback и `play-audio`, формирование обложек `YandexImageProvider`, отсутствие токенов в логах.
2. Сборка и компиляция:
   - `./gradlew :modules:yandexmusic:test`
   - `./gradlew :app:compileArm64FossDebugKotlin`
   - `./gradlew :app:assembleUniversalFossDebug` (и/или `arm64FossDebug`)
3. Ручные сценарии на Android-устройстве / эмуляторе (20 сценариев из п. 12 ТЗ): чистая установка, первый запуск, вход через Яндекс ID, статус подписки, поиск, открытие артиста/альбома/плейлиста, реальное воспроизведение, перемотка, переключение, фон, уведомление, перезапуск, выход, отсутствие сети, истёкшая сессия, сохранность функций Mochy.
