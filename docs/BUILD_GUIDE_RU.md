# Руководство по сборке Yachy Music (Windows / Linux / macOS)

Yachy Music — открытый Android-плеер с интеграцией Яндекс Музыки, созданный как форк [Mochy Music](https://github.com/realidkroo/Mochy-Music) (GPL-3.0).

## 1. Требования к окружению

- **JDK 21** (например, JetBrains Runtime из Android Studio или Eclipse Temurin 21).
- **Android SDK** со следующими компонентами:
  - `platforms;android-37.0` (`compileSdk = 37`)
  - `build-tools;37.0.0`
  - `ndk;27.0.12077973`
  - `cmake;3.22.1`
- **Git** и **Gradle Wrapper** (включён в репозиторий: `gradlew` / `gradlew.bat`).

## 2. Настройка `local.properties`

Создайте в корне проекта файл `local.properties` (он добавлен в `.gitignore`, не коммитьте его):

```properties
sdk.dir=C\:\\Users\\Public
```

(Укажите фактический путь к вашему Android SDK.)

## 3. Установка недостающих компонентов Android SDK (при необходимости)

На Windows (PowerShell):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "C:\Users\Public"
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat" `
  "platforms;android-37.0" "build-tools;37.0.0" "cmake;3.22.1" "ndk;27.0.12077973"
```

## 4. Запуск модульных тестов Яндекс Музыки

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :modules:yandexmusic:test
```

## 5. Быстрая проверка компиляции Kotlin (обязательная проверка из AGENTS.md)

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :app:compileArm64FossDebugKotlin
```

## 6. Сборка Debug APK

### Windows (PowerShell)

Сборка `arm64` FOSS Debug APK (быстрее, подходит для современных Android-смартфонов):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :app:assembleArm64FossDebug
```

Сборка `universal` FOSS Debug APK (все ABI):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :app:assembleUniversalFossDebug
```

### Linux / macOS / Git Bash

```bash
./build.sh --debug
```

## 7. Где искать собранный APK

- `app/build/outputs/apk/arm64Foss/debug/app-arm64-foss-debug.apk`
- `app/build/outputs/apk/universalFoss/debug/app-universal-foss-debug.apk`
- При запуске `./build.sh --debug` копия также сохраняется в `apk-generated/`.

## 8. Установка на устройство через ADB

```powershell
adb install -r app\build\outputs\apk\arm64Foss\debug\app-arm64-foss-debug.apk
```

## 9. Важные замечания по безопасности

- Никогда не коммитьте `local.properties`, пользовательские OAuth-токены или keystore-пароли.
- OAuth-токены Яндекс ID шифруются на устройстве через `SecretVault` (AES-256-GCM с ключом в Android Keystore) и никогда не пишутся в логи.
