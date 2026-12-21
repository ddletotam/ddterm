# ddterm

SSH-, SFTP- и mosh-клиент для Android. Без подписки, без рекламы, открытый код.

Статус: этап 1 — SSH-терминал. План — [PLAN.md](PLAN.md).

## Сборка

Нужны JDK 17+ (OpenJDK; GraalVM не подходит — сбой `jlink` при сборке) и Android SDK (platform 35, build-tools 35.0.0). Путь к SDK —
в `local.properties` (`sdk.dir=…`) или в `ANDROID_HOME`.

    ./gradlew assembleRelease

Результат собирается вне дерева проекта:
`~/.cache/builds/gradle/ddterm/app/outputs/apk/` (на Windows —
`%LOCALAPPDATA%\builds\gradle\ddterm\…`).

Без своего ключа подписи (`~/.config/ddterm-android/keystore.properties`)
сборка подписывается отладочным ключом Android.

## Лицензия

MIT — см. [LICENSE](LICENSE).
