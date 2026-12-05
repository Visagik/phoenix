# Phoenix — передача проекта в новый чат

Версия на момент записи: **3.9.69** (versionCode 83), 05.12.2026. Прежний текст (для 3.9.54) заменён целиком. Подробности по версиям — `CHANGELOG.md`, планы — `docs/NEXT_3.9.70.md`, решения и «кто решает» — `ARCHITECTURE.md`, правила работы — `CLAUDE.md` и `docs/roles/`.

## 1. Что это и для кого
- Phoenix — клиент VPN (ядро Xray) для Android и сборщик конфигов, Kotlin, Compose Material3, пакет `com.phoenix.app`. Репозиторий `Visagik/phoenix`. Есть окно для Linux (`desktop/`).
- Владелец (ник Hi_be) — студент колледжа, сетевое/системное администрирование; Gradle, телефон и планшет — у него. Общение по-русски, коротко, по делу.
- Контекст: в России блокировки двух видов — **белые списки** (открыто только российское) и **чёрные** (закрыты отдельные адреса). Приложение само определяет тип, ведёт отдельные наборы данных для каждого режима и меняет сервер под открытое приложение.

## 2. Архитектура в двух абзацах
Приложение собирает конфиги из источников (`Collector`, ночью и по расписанию), проверяет их (`Recheck`: отсев по TCP, настоящая задержка через ядро, сервисы и цели), выбирает лучший и запускает службу `PhoenixVpnService` (TUN, ядро Xray, мониторы здоровья, сети, режима и открытого приложения). Служба при сбое меняет сервер (`failover`), при смене сети или режима переопределяет режим (`ModeDetector`), пишет журнал (`Storage.log`). Решения собраны в небольшие чистые объекты, у которых есть тесты на JVM; «вопрос → кто решает → файл» — в `ARCHITECTURE.md`, перед новым правилом ищи там, а не заводи второй источник решения.

Два варианта сборки (`flavorDimensions edition`): **full** (arm64, Android 10+, `BuildConfig.LITE=false`) и **Lite** (для планшета, Android 6+, пакет `…lite`, 32-битная библиотека, ограничения в `LiteProfile.kt`). Различия — только через `LiteProfile.ON` и `BuildConfig.LITE`. Чистая логика не должна зависеть от Android: такие файлы перечислены в `tools/kt-harness/pure.txt` и компилируются и проверяются без Gradle.

## 3. Где что живёт (`app/src/main/java/com/phoenix/app`)
- **Сбор:** `Collector`, `Scheduler`/`Schedule`, `SourceAudit`, `SourceStats`, `UserSources`, `Dedup`, `Storage`, `Repository`, `Backup`/`AutoBackup`.
- **Проверка и выбор серверов:** `ServerSearch`, `Recheck`, `SearchPool`, `ServiceFailover` и соседние файлы, `Targets`, `TargetsWorker`, `Quarantine`, `ProbeLoad`.
- **VPN и режимы:** `PhoenixVpn.kt` (служба; карта — `docs/PHOENIXVPN_MAP.md`), `ServiceMonitors`, `ServiceNetwork`, `ServiceNotify`, `ServiceTunnel`, `XrayConfig`, `XrayCore`, `BlockDetector`/`ModeDetector`, `SwitchControl`, `HealthPace`.
- **Обновления:** `UpdateCheck` (чистая: разбор релиза, выбор файла по варианту, отпечатки подписи), `UpdateChecker` (сеть, уведомление), `UpdateInstaller` (скачивание, проверка суммы и подписи), `ChannelPicker` (выбор «Обычная» / «Для тестировщиков», только full).
- **Интерфейс:** `MainScreen`, `HomeScreen`, `ServersScreen`, `SettingsMain` и соседние `Settings*`, `OnboardingScreen`/`Onboarding` (шаги обучения с номером набора), `WhatsNew`, `Facts`, `TipsPage`.
- **Настройки:** `AppSettings` (SharedPreferences), `SettingsKeys` (что идёт в копию настроек; сторож в тестах требует решения по каждому ключу).
- **Тексты:** `tr("русская строка")`, русский — ключ; 7 языков в `tools/i18n/src/*.tsv`, добавление — `tools/i18n/addkeys.py`, проверка — `tools/i18n/check.py`.
- **Десктоп:** `desktop/` (Compose Desktop, Xray + системный прокси; сеть через NetworkManager, сон через logind, KDE/GNOME), описание — `desktop/README.md`, `docs/LINUX_PARITY.md`, `docs/LINUX_PORT_MAP.md`.
- **Журнал:** формат — `docs/LOG_FORMAT.md`; разбор журналов — `tools/logscan/scan.py`.

Большие файлы целиком не читать (`PhoenixVpn.kt`, `MainViewModel.kt`): искать по именам функций.

## 4. Как собирать и проверять
- Проверки без Gradle (в рабочей среде Sonnet): `bash tools/kt-harness/run.sh`, `bash tools/kt-harness/syn.sh`, `python3 tools/i18n/check.py`, `bash tools/check-docs.sh`, `bash desktop/tools/check.sh`; перед выпуском ещё `bash tools/release-check.sh`.
- Сборка APK — у владельца (Arch Linux, проект `/home/roma/AndroidStudioProjects/phoenix`): готовая команда с распаковкой архива шага и `-PphoenixVersionName=<версия>-dev` — в `docs/roles/SONNET.md`, раздел «Команда сборки (APK)». Debug по умолчанию; Lite — `:app:assembleLiteDebug :app:lintLiteDebug`.
- Android SDK у владельца `/home/roma/Android/Sdk`; переменную `ANDROID_SDK_ROOT` перед сборкой сбрасывают.

## 5. Как выпускать
- Полный порядок — `RELEASING.md` и `docs/RELEASE_CHECKLIST.md` (проходится при каждом выпуске). Версия и код меняются только в `app/build.gradle.kts`.
- В выпуске два APK: full (без «lite» в имени) и Lite (с «lite»); правило имён файлов и выбора варианта — `RELEASING.md`, раздел «Имена файлов и выбор версии».
- Подпись пока debug-ключом машины владельца (`~/.android/debug.keystore`); в заметках строка `Подпись: <SHA-256>`. Переход на постоянный ключ — `docs/KEY_ROTATION.md`, запланирован на 3.9.70.
- Секреты, ключи и адреса серверов в проект и архивы не попадают.

## 6. Роли
Работают два чата, между ними — владелец: **Opus** проверяет (разбор причин, задания, приём архивов), **Sonnet** исполняет (правки по заданию, тесты, отчёт, архив, остановка после шага). Подробно — `docs/roles/WORKFLOW.md`, `OPUS.md`, `SONNET.md`. Sonnet не коммитит и не выпускает; «на устройстве не проверено» пишется в каждом отчёте, где так и есть.

## 7. Что дальше
См. `docs/NEXT_3.9.70.md`: release-сборка (R8), ротация ключа, первый запуск и сбор, проверки сервисов, уведомление, батарея и скорость по `docs/audits/`.
