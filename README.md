<div align="center">

# Yachy Music

**Открытый музыкальный плеер для Android с интеграцией Яндекс Музыки — форк [Mochy Music](https://github.com/realidkroo/mochy-music)**

**Free & open-source Android music player with native Yandex Music integration — forked from [Mochy Music](https://github.com/realidkroo/mochy-music) by realidkroo**

<sub>GNU GPL-3.0 · Android 8.0+ · Material 3 · Без рекламы и платных функций</sub>

</div>

> [!IMPORTANT]
> **Отказ от ответственности / Disclaimer**
>
> **Yachy Music** — независимый open-source форк [Mochy Music](https://github.com/realidkroo/mochy-music) (`realidkroo`), изначально основанного на [ViviMusic](https://github.com/vivizzz007/vivi-music) и [Metrolist](https://github.com/MetrolistGroup/Metrolist).
>
> **Yachy Music не аффилирован с Яндексом и не одобрен им.** Для полного воспроизведения треков из Яндекс Музыки требуется ваш собственный аккаунт Яндекс ID и активная подписка Яндекс Плюс. Приложение не содержит обходов DRM, не запрашивает ваш пароль от Яндекса и не поддерживает постоянное скачивание защищённого контента Яндекс Музыки.
>
> *Yachy Music is an independent open-source fork of Mochy Music with Yandex Music integration. Not affiliated with or endorsed by Yandex. Requires your own Yandex ID account and active Yandex Plus subscription for full playback.*

---

## Что нового в Yachy Music / What's New

- **Интеграция Яндекс Музыки (встроенный модуль `:modules:yandexmusic`)**:
  - **Безопасный вход через Яндекс ID (OAuth 2.0 Device Flow)**: подтверждение входа по одноразовому коду в системном браузере — пароль от Яндекса никогда не вводится в приложение; токен шифруется в `SecretVault` (Android Keystore AES-256-GCM) и автоматически маскируется в логах (`SecretGuard`).
  - **Проверка подписки Яндекс Плюс**: отображение статуса аккаунта и подписки без обходов ограничений.
  - **Потоковое воспроизведение в общем плеере Media3 / ExoPlayer**: поддержка качества `FLAC` (Lossless, при наличии у трека и подписки), `MP3 320`, `MP3 192`, `Auto`, со всеми аудиоэффектами Audio Lab, очередью, фоновым воспроизведением, мини-плеером и системными уведомлениями.
  - **Поиск и каталог**: треки, альбомы, исполнители, плейлисты и прямые ссылки `music.yandex.*`.
  - **Библиотека и синхронизация**: понравившиеся треки (лайки), плейлисты пользователя, сохранённые альбомы, любимые исполнители и история прослушивания.
  - **«Моя волна» (Rotor)** и отправка событий воспроизведения (`play-audio` / `rotor` feedback).
  - **Синхронизированные тексты песен (LRC)** из Яндекс Музыки в общем экране текстов.
- **Сохранены все возможности Mochy Music**: модульная BYOS-архитектура, Audio Lab, динамические темы Material 3, Android Auto, другие провайдеры и полная русская + английская локализация.

## Как войти в Яндекс Музыку / How to Sign In

1. Откройте **Настройки → Интеграции → Яндекс Музыка** (*Settings → Integrations → Yandex Music*).
2. Нажмите **«Войти через Яндекс ID»** (*Sign in with Yandex ID*).
3. Приложение получит одноразовый код, скопирует его в буфер обмена и откроет официальную страницу подтверждения Яндекс ID в вашем браузере.
4. Подтвердите вход в браузере — Yachy Music автоматически завершит авторизацию и проверит статус Яндекс Плюс.

## Документация / Documentation

- [docs/BUILD_GUIDE_RU.md](docs/BUILD_GUIDE_RU.md) — подробная инструкция по сборке APK на Windows и Linux.
- [docs/YACHY_ARCHITECTURE_AUDIT.md](docs/YACHY_ARCHITECTURE_AUDIT.md) — аудит архитектуры Mochy Music и выбор точек интеграции.
- [docs/YANDEX_MUSIC_INTEGRATION.md](docs/YANDEX_MUSIC_INTEGRATION.md) — техническая спецификация модуля `:modules:yandexmusic`.
- [docs/TEST_REPORT.md](docs/TEST_REPORT.md) — отчёт по автоматическому и ручному тестированию.
- [NOTICE](NOTICE) — юридические уведомления, лицензия GPL-3.0 и благодарности upstream-проектам.

## Быстрая сборка / Quick Build

```bash
# Проверка компиляции (обязательный базовый таргет)
./gradlew :app:compileArm64FossDebugKotlin

# Сборка Debug APK для современных телефонов (arm64)
./gradlew :app:assembleArm64FossDebug
```

Подробнее о требованиях к JDK 21, Android SDK/NDK и сборке на слабых ПК (4 ГБ ОЗУ) см. в [docs/BUILD_GUIDE_RU.md](docs/BUILD_GUIDE_RU.md).

---

## Upstream: Mochy Music

<img width="7956" height="4176" alt="Frame 67" src="https://github.com/user-attachments/assets/db6900d0-75e9-4a81-9071-dd74e6749d71" />

<div align="center">

  <sub>Yachy Music is built upon Mochy Music — a free and open-source music streaming app for Android by realidkroo.</sub>
  
  <div style="display: flex; gap: 0.5rem; align-items: center;">
    <a href="https://github.com/realidkroo/mochy-music/releases"><img src="https://shieldcn.dev/github/downloads/realidkroo/mochy-music.svg?mode=dark&radius=999&font=geist&split=true&height=28&fontSize=13&labelColor=1e1e2e&labelTextColor=ffffff&color=313244&valueColor=ffffff&logoColor=fab387" alt="Mochy Downloads counter" /></a>
    <a href="https://github.com/realidkroo/mochy-music/stargazers"><img src="https://shieldcn.dev/github/stars/realidkroo/mochy-music.svg?mode=dark&radius=999&font=geist&split=true&height=28&fontSize=13&labelColor=1e1e2e&labelTextColor=ffffff&color=313244&valueColor=ffffff&logoColor=f9e2af" alt="Mochy Stars counter" /></a>
    <a href="https://github.com/Maarkevich/Yachy-Music"><img src="https://shieldcn.dev/badge/Android-8.0%2B-313244.svg?mode=dark&radius=999&font=geist&split=true&height=28&fontSize=13&labelColor=1e1e2e&labelTextColor=ffffff&color=313244&valueColor=ffffff&logo=android&logoColor=94e2d5" alt="Android 8.0+" /></a>
    <a href="https://github.com/realidkroo/mochy-music/releases/latest"><img src="https://shieldcn.dev/github/release/realidkroo/mochy-music.svg?mode=dark&radius=999&font=geist&split=true&height=28&fontSize=13&labelColor=1e1e2e&labelTextColor=ffffff&color=313244&valueColor=ffffff&logoColor=cba6f7" alt="Mochy Latest release" /></a>
    <a href="https://discord.gg/4DAafDMxZb"><img src="https://shieldcn.dev/badge/Discord-Join%20Server-313244.svg?mode=dark&radius=999&font=geist&split=true&height=28&fontSize=13&labelColor=1e1e2e&labelTextColor=ffffff&color=313244&valueColor=ffffff&logo=discord&logoColor=b4befe" alt="Mochy's bar, Discord server" /></a>
  </div>
</div>

> [!WARNING]
> <details>
>   <summary>The use of Mochy / Yachy Music to access third-party music services may violate those services' Terms of Service.</summary>
>   <p>You use Yachy Music at your own risk. You are solely responsible for any consequences. Contributors to Yachy Music and Mochy Music are not liable for damages, claims, or actions against your account.</p>
> </details>
>
> Upstream Mochy documentation can be found on [mochy.fun/wiki](https://mochy.fun/wiki/)

---

## Credits & Upstream Projects

### These incredible projects helped Yachy Music & Mochy a ton, check them out!

| Project | Creator | Why |
| --- | --- | --- |
| [Mochy Music](https://github.com/realidkroo/mochy-music) | [realidkroo](https://github.com/realidkroo) | **Upstream project Yachy Music is forked from** |
| [Vivi-music](https://github.com/vivizzz007/vivi-music) | [vivizzz007Z](https://github.com/vivizzz007Z) | What Mochy is based on |
| [Metrolist](https://github.com/MetrolistGroup/Metrolist) | [MetrolistGroup](https://github.com/MetrolistGroup) | Base framework |
| [ArchiveTune](https://github.com/rukamori/ArchiveTune) | [Rukamori](https://github.com/rukamori) | Design and inspiration |
| [Monochrome](https://github.com/monochrome-music/monochrome) ([website](https://monochrome.st)) | [monochrome-music](https://github.com/monochrome-music) | FLAC streams |
| [AutoEq](https://autoeq.app) |  | Equalizer database |
| [InnerTubeX](https://github.com/MetrolistGroup/innertubex) | [MetrolistGroup](https://github.com/MetrolistGroup) | YouTube stream extraction library |
| [Kurl](https://github.com/johnshields/kurl) | [John Shields](https://github.com/johnshields) | Default link resolver for sharing to different apps |
| [Redomi](https://github.com/acszo/Redomi) | [acszo](https://github.com/acszo) | Finding songs across streaming services |
| [yandex-music-api](https://github.com/MarshalX/yandex-music-api) | [MarshalX](https://github.com/MarshalX) | Public open-source API documentation reference for Yandex Music endpoints |

### Lyrics APIs Mochy uses

| Project | Creator | Why |
| --- | --- | --- |
| [SimpMusic](https://github.com/maxrave-dev/SimpMusic) | [maxrave-dev](https://github.com/maxrave-dev) | |
| [LRCLib](https://github.com/tranxuanthang/lrclib) ([website](https://lrclib.net/)) | [tranxuanthang](https://github.com/tranxuanthang) | |
| [lrc.red](https://lrc.red) |  | Word-timed lyrics |
| [LyricsPlus](https://github.com/ibratabian17/LyricsPlus) | [Ibra Al Tabian](https://github.com/ibratabian17) | |
| [Better Lyrics API](https://github.com/better-lyrics/api) | [Boidushya](https://github.com/boidushya) | |
| [Unison Lyrics](https://github.com/better-lyrics/unison) | [Boidushya](https://github.com/boidushya) | |

## Upstream Mochy Star History & Contributors

<a href="https://www.star-history.com/?repos=realidkroo%2Fmochy-music&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=realidkroo/mochy-music&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=realidkroo/mochy-music&type=date&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=realidkroo/mochy-music&type=date&legend=top-left" />
 </picture>
</a>

<a href="https://github.com/realidkroo/mochy-music/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=realidkroo/mochy-music" />
</a>

## License

This project is licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE) for details.
