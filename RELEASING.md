# Выпуск Phoenix

Перед каждым выпуском — обязательный список `docs/RELEASE_CHECKLIST.md` и скрипт `bash tools/release-check.sh` (перед публикацией — с `--final`).

## Один раз: постоянный ключ подписи
1. Сверить отпечаток опубликованного APK и ключа на машине:
   ```
   apksigner verify --print-certs phoenix-3.9.64-debug.apk
   keytool -list -v -keystore ~/.android/debug.keystore -storepass android
   ```
   Если SHA-256 совпали — этот ключ и станет постоянным (обновление поверх сохранит данные).
   Если нет — один раз понадобится переустановка (данные переносятся через «Экспорт и импорт»).
2. Скопировать ключ вне репозитория и сменить пароль:
   ```
   mkdir -p ~/keys && cp ~/.android/debug.keystore ~/keys/phoenix-release.jks
   keytool -storepasswd -keystore ~/keys/phoenix-release.jks
   keytool -keypasswd -alias androiddebugkey -keystore ~/keys/phoenix-release.jks   # если откажет (PKCS12) — достаточно первой
   ```
   Копию файла — в менеджер паролей и на отдельный носитель. Потеряете ключ — обновление поверх станет невозможным.
3. Локально: файл `keystore.properties` в корне проекта (он в `.gitignore`):
   ```
   storeFile=/home/roma/keys/phoenix-release.jks
   storePassword=...
   keyAlias=androiddebugkey
   keyPassword=...
   ```
   Проверка: `./gradlew :app:assembleFullRelease` → `app/build/outputs/apk/full/release/`.
4. Для автовыпуска: секреты репозитория (Settings → Secrets → Actions):
   `PHOENIX_KEYSTORE_B64` (`base64 -w0 ~/keys/phoenix-release.jks`), `PHOENIX_STORE_PASSWORD`, `PHOENIX_KEY_PASSWORD`, `PHOENIX_KEY_ALIAS`.
5. Заполнить `tools/core.lock`: `TAG` релиза ядра в 2dust/AndroidLibXrayLite и `SHA256` (`sha256sum app/libs/libv2ray.aar`).

## Выпуск одной командой (с 3.9.70)
`bash tools/make-release.sh <версия>` (например `3.9.70`) собирает весь выпуск в `dist/<версия>/` (папка в `.gitignore`):
1. Gradle: `-PphoenixVersionName=<версия> :app:assembleFullRelease :app:assembleFullDebug :app:assembleLiteDebug :app:lintFullRelease` (`SKIP_LINT=1` — без lint, если он падает, а выпуск нужен).
2. Подпись `tools/sign-release.sh`: full release и full debug — `full` (старый ключ + новый с родословной), Lite — `lite` (только новый).
3. Имена: `phoenix-<v>.apk` (full release), `phoenix-<v>-debug.apk` (full debug), `phoenix-lite-<v>-debug.apk` (Lite).
4. `SHA256SUMS.txt` по трём файлам; `NOTES_SIGNING.txt` — готовая строка `Подпись: <прежний> <новый>` (оба отпечатка из `keys/FINGERPRINTS.txt`, прежний первым). Если в `RELEASE_NOTES_<v>.md` строка `Подпись:` пустая, скрипт сам вписывает в неё эту строку; заполненную не трогает.
5. Проверки: у всех трёх файлов один `versionCode` (`aapt2 dump badging`), `versionName` равна версии без `-dev`; затем `bash tools/release-check.sh --final`.
Любая ошибка — остановка; недособранная папка переименовывается в `dist/<версия>.FAILED` с файлом `FAILED.txt` (в `dist/<версия>` остаётся только готовый выпуск; если она уже есть, скрипт не запускается).

**Что загрузить в релиз GitHub:** три APK и `SHA256SUMS.txt`. **Порядок важен: первым `phoenix-<v>.apk`.** Установленная 3.9.69 (и более старые) берут из релиза *первый* свой файл без слова `lite` и про `debug` в имени ничего не знают; список файлов GitHub отдаёт в порядке загрузки. Поэтому сначала создайте релиз только с `phoenix-<v>.apk` и заметками, затем по одному добавьте `phoenix-<v>-debug.apk`, `phoenix-lite-<v>-debug.apk`, `SHA256SUMS.txt` (`gh release upload`, по одному вызову на файл). После публикации проверьте, что первым идёт нужный: `gh api repos/Visagik/phoenix/releases/latest --jq '.assets[].name'`.
**Публикация 3.9.70 (порядок гарантирует, что первым файлом будет `phoenix-3.9.70.apk`):**
```
git tag v3.9.70 && git push && git push --tags && \
gh release create v3.9.70 dist/3.9.70/phoenix-3.9.70.apk --title "Phoenix 3.9.70" --notes-file RELEASE_NOTES_3.9.70.md && \
gh release upload v3.9.70 dist/3.9.70/phoenix-3.9.70-debug.apk dist/3.9.70/phoenix-lite-3.9.70-debug.apk dist/3.9.70/SHA256SUMS.txt
```
Lite 3.9.69 не умеет заранее сказать «нужна переустановка», поэтому в заметках 3.9.70 это написано прямо.
**Что вставить в заметки:** строку из `dist/<v>/NOTES_SIGNING.txt` (если скрипт не вписал её сам) и текст из `RELEASE_NOTES_<v>.md`.
Кто что получит: 3.9.69 без выбора — `phoenix-<v>.apk` (Обычная; при условии порядка выше); выпуск 3.9.70 и новее по `pickApk` — «Обычная» → `phoenix-<v>.apk`, «Для тестировщиков» → `phoenix-<v>-debug.apk`, Lite → `phoenix-lite-<v>-debug.apk`. Те, кто не видел карточку выбора (прежние пользователи с серверами при `onboardingSeen == 0`), канал не выбирали и получают «Обычную» (`pickApk(…, channel = null)`).

Ручной порядок ниже — запасной, если скрипт недоступен.

## Быстрый выпуск вручную (debug-подпись)
Пока `tools/core.lock` и секреты CI не заполнены, workflow `release` на теге остановится на проверках (красный ✗ — это ожидаемо, релиз он не создаст).
```
./gradlew :app:assembleFullDebug
cp app/build/outputs/apk/full/debug/app-full-debug.apk phoenix-3.9.68-debug.apk
sha256sum phoenix-3.9.68-debug.apk
git add -A && git commit -m "Phoenix 3.9.68" && git push
gh release create v3.9.68 phoenix-3.9.68-debug.apk --title "Phoenix 3.9.68" --notes-file RELEASE_NOTES_3.9.68.md
```
Подпись должна совпасть с установленной сборкой (debug-ключ этой машины), иначе обновление поверх не встанет.
**С 3.9.69 в выпуске ровно два APK: full (без «lite» в имени) и Lite (с «lite»)** — шаг 30. Приложение начиная с 3.9.68 само ищет в релизе свой файл (`UpdateCheck.isOwnApk`), поэтому отдельный предрелиз `-lite` больше не нужен. Порядок загрузки:
```
gh release create v<версия> phoenix-<версия>-debug.apk --title "Phoenix <версия>" --notes "…"
gh release upload v<версия> phoenix-lite-<версия>-debug.apk
```
Проверка после публикации — оба файла на месте:
```
gh api repos/Visagik/phoenix/releases/latest --jq '.assets[].name'
```
Имя файла Lite обязательно с «lite», имя файла full — без: по этому приложение (начиная с 3.9.68) ищет в релизе свой файл.

### Имена файлов и выбор версии (с 3.9.69)
| Файл в релизе | Что это |
|---|---|
| `phoenix-<v>-debug.apk` | full, debug (как сейчас) |
| `phoenix-<v>.apk` | full, release (появится с 3.9.70) |
| `phoenix-lite-<v>-debug.apk` | Lite |

Приложение выбирает файл правилом `UpdateCheck.pickApk`: среди своих файлов (`isOwnApk`) при выборе пользователя «Для тестировщиков» (`updateChannel == "debug"`) берётся файл со словом `debug` в имени, иначе — файл без него; если нужного нет, берётся первый свой. Lite выбор не учитывает. Отсюда: имя release-файла full не должно содержать `debug`, а имя debug-файла — обязано. Если в релизе оба файла full, «Обновления» предлагают и ту же версию в другом варианте (`sameVersionOffer`); если файл один — не предлагают.

В описание релиза в каждом выпуске добавляйте строку `Подпись: <SHA256 сертификата>` (`keytool -list -v -keystore ~/.android/debug.keystore -storepass android | grep SHA256`; можно вставлять как печатает keytool, с двоеточиями): по ней приложение заранее поймёт, что поверх не встанет, и предложит копию и переустановку.
Перед выпуском сверьте отпечаток ключа машины с прошлым релизом: `apksigner verify --print-certs <apk из прошлого релиза> | grep SHA-256`.
**При смене ключа с ротацией (3.9.70, см. `docs/KEY_ROTATION.md`)** в описании два отпечатка, **первой** строкой — прежний ключ, второй — новый:
```
Подпись: EE:11:…:A7:C6 (прежний ключ, обновление встаёт поверх)
Подпись нового ключа: <SHA256 нового сертификата>
```
Первой строкой именно прежний: версии 3.9.65–3.9.68 берут первый найденный отпечаток. Начиная с 3.9.69 приложение читает все отпечатки и считает, что переустановка нужна, только если ни один не совпал ни с одним ключом установленного приложения.

Храните копию `~/.android/debug.keystore` вне проекта (переезд системы = новый ключ = обновление поверх не встанет).

## Как проверить самообновление
1. Собрать предыдущую версию: `./gradlew :app:assembleFullDebug -PphoenixVersionName=<прошлая> -PphoenixVersionCode=<код − 1>` и установить на телефон.
2. Выпустить новую версию (см. выше).
3. На телефоне: «Ещё → Обновления» (или дождаться уведомления) → «Скачать и установить». Проверить: контрольная сумма сошлась, установка поверх, настройки и цели на месте, версия новая.

## Каждый выпуск
1. Поднять `versionCode` и `versionName` в `app/build.gradle.kts`, написать `RELEASE_NOTES_<версия>.md`, обновить CHANGELOG.
2. `git commit`, затем `git tag v<версия> && git push && git push --tags`.
3. CI соберёт подписанный APK, проверит тег, заметки и ядро, посчитает SHA-256 и создаст GitHub Release (APK, `SHA256SUMS.txt`, `mapping-<версия>.txt`, отпечаток подписи).

## Проверка release на телефоне (сжатие кода включено)
Обновление поверх 3.9.64 с сохранением настроек; подключение; смена и «умная» смена сервера; цель с вариантом А; движок hev вкл./выкл.;
перепроверка и замер скорости; ночной сбор по будильнику и после перезагрузки; плитка, виджет, кнопки уведомления;
диагностика и сохранение журнала; самообновление на следующую версию.

## Проверочная release-сборка
Release собирается так же, как debug, но с R8 (сжатие без переименования, `app/proguard-rules.pro`). Чтобы такая сборка встала поверх установленной debug-версии, её подписывают тем же ключом: у владельца в корне проекта создаётся `keystore.properties` (файл в `.gitignore`, в репозиторий и в архивы не попадает), пока ключ не сменён:
```
storeFile=/home/roma/.android/debug.keystore
storePassword=android
keyAlias=androiddebugkey
keyPassword=android
```
Это стандартные пароли debug-ключа Android, не секрет. После смены ключа (`docs/KEY_ROTATION.md`) файл переписывается под новый ключ. Нет файла и переменных `PHOENIX_*` — release собирается без подписи, сборка не падает (такой APK не поставить).

Сборка: `./gradlew -PphoenixVersionName=<версия>-dev :app:assembleFullRelease :app:lintFullRelease`, APK — `app/build/outputs/apk/full/release/`. Тип сборки виден в журнале: строка `ENV: Phoenix … · сборка release` (или `debug`). Вернуться на debug можно поверх, обычной командой сборки debug.

## Выпуск с подписью новым ключом (с 3.9.70)
Порядок: **сборка → `tools/sign-release.sh` → проверка**. Gradle не меняется: он собирает APK, а подписывает его скрипт.
1. Собрать APK: full — `:app:assembleFullDebug` (или `…Release`), Lite — `:app:assembleLiteDebug`.
2. Подписать: `bash tools/sign-release.sh <вход.apk> <выход.apk> full` или `… lite`. **full** — старым ключом, затем новым с родословной (`keys/phoenix.lineage`, `--rotation-min-sdk-version 28`); **lite** — только новым ключом, без родословной. Ключи и пароли скрипт берёт из `keystore.properties` (корень проекта, вне git) или из переменных окружения, в аргументы и в вывод они не попадают:
   ```
   # старый ключ (у владельца это debug-ключ; в Gradle те же четыре строки используются для release-сборки)
   storeFile=…  storePassword=…  keyAlias=…  keyPassword=…
   # новый ключ (алиас по умолчанию phoenix; пароль ключа по умолчанию равен паролю хранилища)
   newStoreFile=…  newStorePassword=…  newKeyAlias=…  newKeyPassword=…
   ```
   Переменные окружения: `PHOENIX_KEYSTORE`, `PHOENIX_STORE_PASSWORD`, `PHOENIX_KEY_ALIAS`, `PHOENIX_KEY_PASSWORD` и `PHOENIX_NEW_KEYSTORE`, `PHOENIX_NEW_STORE_PASSWORD`, `PHOENIX_NEW_KEY_ALIAS`, `PHOENIX_NEW_KEY_PASSWORD`. `apksigner` берётся из последней версии `$ANDROID_HOME/build-tools/*`; входной файл должен быть выровнен (сборки Gradle такие).
3. Проверка делается самим скриптом (у старого ключа в родословной обязательно `Has permission capability: true` — иначе установка поверх падает с `INSTALL_FAILED_DUPLICATE_PERMISSION`, и `Has rollback capability: false`) (`apksigner verify -v --print-certs`, для full ещё `apksigner lineage --in <выход.apk> -v --print-certs`) и завершается ошибкой, если: нет схемы v3; в выводе `verify` есть отпечаток, которого нет в `keys/FINGERPRINTS.txt`; **full** — в `verify` нет нового ключа (для APK с родословной он, как правило, показывает только текущий ключ; старый там не обязателен, но и не ошибка), в `lineage` нет обоих ключей, старый не первый, у старого `Has rollback capability: true`; **lite** — нет нового или есть старый. Если `apksigner` вообще не выводит строку про rollback, скрипт предупреждает и просит проверить вручную.
4. Перед публикацией: `bash tools/release-check.sh --final` (в проекте нет `.jks`, `.keystore`, `keystore.properties` и настоящих паролей; `keys/phoenix.lineage` и `keys/FINGERPRINTS.txt` на месте).
5. В заметках релиза строка `Подпись:` с **двумя** отпечатками, **прежний первым** (оба в `keys/FINGERPRINTS.txt`): прежний debug-ключ, затем новый ключ. Отладочные сборки владельца подписаны тем же новым ключом, отдельного третьего отпечатка нет. Версии приложения 3.9.65–3.9.68 берут первый найденный, 3.9.69 и новее — все. Lite показывает «нужна переустановка», пока установлена с прежним ключом (прежний отпечаток для неё не считается).

Файлы `keys/phoenix.lineage` и `keys/FINGERPRINTS.txt` — публичные, лежат в репозитории; остальное в `keys/` в git не попадает (`.gitignore`).

