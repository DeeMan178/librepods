# Как собрать LibrePods (Android) самому

Инструкция для тех, кто хочет получить APK из исходников. Проверено на Linux;
на macOS и Windows команды те же, отличается только установка JDK и Android SDK.

## 0. Готовая сборка без установки инструментов

Если не хочется ставить JDK/SDK, APK собирает GitHub Actions:

1. Откройте **https://github.com/DeeMan178/librepods/releases**.
2. Скачайте последний `LibrePods-debug.apk`.
3. Откройте файл на телефоне и разрешите установку из этого источника.

Каждый пуш в ветку `arena/93eecffd-librepods` автоматически запускает
workflow **Build APK** и публикует новый релиз `apk-<номер>`.

> Debug APK подписан отладочным ключом — для личного использования этого достаточно.
> Release-сборка требует ключ подписи (`RELEASE_KEYSTORE_FILE` и др. в secrets).

## 1. Что нужно установить

| Что | Версия | Зачем |
| --- | --- | --- |
| JDK | **21** (Zulu или Temurin) | Gradle и Kotlin |
| Android SDK (cmdline-tools) | последняя | `compileSdk = 37` |
| NDK | **30.0.14904198** | нативная часть (хук L2CAP) |
| Python | 3.8+ | проверка переводов |

Проверить Java: `java -version` должен показать `openjdk 21`.

## 2. Android SDK и NDK

```bash
# путь по умолчанию; можно указать свой через переменную ANDROID_HOME
mkdir -p ~/Android/Sdk/cmdline-tools
cd ~/Android/Sdk/cmdline-tools

# скачайте commandlinetools-<os>-<version>_latest.zip с
# https://developer.android.com/studio#command-line-tools-only и распакуйте
unzip commandlinetools-linux-*.zip && mv cmdline-tools latest

export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

yes | sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-37" "build-tools;37.0.0"
sdkmanager "ndk;30.0.14904198"
```

Если Gradle не видит SDK, создайте `android/local.properties`:

```properties
sdk.dir=/home/<вы>/Android/Sdk
```

## 3. Сборка

```bash
cd android
./gradlew assembleFossDebug      # отладочный APK (без подписи релизным ключом)
./gradlew assembleFossRelease    # релизный APK (без подписи = не устанавливается)
```

Готовый файл:

```
android/app/build/outputs/apk/foss/debug/app-foss-debug.apk
```

Установка:

```bash
adb install -r android/app/build/outputs/apk/foss/debug/app-foss-debug.apk
```

### Варианты сборки (flavors)

| Flavor | Что это |
| --- | --- |
| `foss` | версия для GitHub / F-Droid, оплата через GitHub Sponsors |
| `play` | версия для Google Play (minSdk 36, billing через Play) |

Почти всем нужен `foss`.

### Полный набор артефактов (как в CI)

```bash
cd android
./gradlew packageReleaseArtifacts
ls ../release
# LibrePods-FOSS-v<версия>-release.apk  — APK
# LibrePods-FOSS-v<версия>-debug.apk    — отладочный APK
# LibrePods-FOSS-v<версия>-release.zip  — модуль Magisk/root
# *.aab                                 — пакет для Google Play
```

## 4. Подпись релизной сборки (необязательно)

Без ключа релизный APK собирается неподписанным. Чтобы подписать, добавьте в
`android/local.properties`:

```properties
RELEASE_STORE_FILE=../release.keystore
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

`local.properties` и `*.keystore` уже в `.gitignore` — коммитить их нельзя.

## 5. Проверка переводов

```bash
python3 scripts/check_translations.py
```

Скрипт сверяет каждый `values-<язык>/strings.xml` с `values/strings.xml`:
находит отсутствующие ключи, неправильные `%s`/`%d` и ссылки `R.string.*`,
которых нет в ресурсах. Возвращает код 1 при ошибке — поэтому запускается в CI.
С флагом `--strict` падает и на неполном переводе.

## 6. Частые проблемы

| Симптом | Причина и решение |
| --- | --- |
| `SDK location not found` | нет `android/local.properties` или `ANDROID_HOME` |
| `NDK not configured` / `ndk;30.0.14904198` | не установлен NDK нужной версии: `sdkmanager "ndk;30.0.14904198"` |
| `Unsupported class file major version` | JDK не 21 (`java -version`) |
| Сборка падает на `processDebugResources` | чаще всего битый XML или лишний ключ в `values-*`; запустите проверку переводов |
| Долгая первая сборка | скачиваются зависимости Gradle и Compose, это нормально |

## 7. Русский язык

Перевод лежит в `android/app/src/main/res/values-ru/strings.xml`.
Язык приложения берётся из системных настроек: если в Android выбран русский,
LibrePods тоже будет на русском. Отдельного переключателя в приложении нет.
