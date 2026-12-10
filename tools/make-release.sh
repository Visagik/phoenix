#!/usr/bin/env bash
# Собирает весь выпуск одной командой: три подписанных APK, суммы и строка «Подпись:» для заметок — в dist/<версия>/.
# Запуск (у владельца, из корня проекта):  bash tools/make-release.sh <версия>     например 3.9.70
#   SKIP_LINT=1 bash tools/make-release.sh 3.9.70   — без lint (если он падает, а выпуск нужен)
# Нужны: ANDROID_HOME (build-tools с apksigner и aapt2), keystore.properties с обоими ключами (см. RELEASING.md), keys/ в проекте.
# Любая ошибка — остановка; недособранная папка не остаётся под именем dist/<версия>: она переименовывается в dist/<версия>.FAILED с файлом FAILED.txt.
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1
die() { echo "ОШИБКА: $*" >&2; exit 1; }

[ "$#" -eq 1 ] || die "нужен один аргумент — версия, например 3.9.70"
V="$1"
echo "$V" | grep -qE '^[0-9]+\.[0-9]+\.[0-9]+$' || die "версия «$V» должна быть вида 3.9.70 (без -dev и других хвостов)"

DIST="$ROOT/dist"
FINAL="$DIST/$V"
WORK="$DIST/$V.partial"
[ ! -e "$FINAL" ] || die "dist/$V уже есть: удалите или переименуйте его и запустите снова"
rm -rf "$WORK" "$DIST/$V.FAILED"
mkdir -p "$WORK" || die "не удалось создать dist/$V.partial"

failed() {
  local why="$*"
  echo "ОШИБКА: $why" >&2
  echo "$why" > "$WORK/FAILED.txt"
  rm -rf "$DIST/$V.FAILED"; mv "$WORK" "$DIST/$V.FAILED" 2>/dev/null
  echo "Недособранный выпуск помечен: dist/$V.FAILED (в dist/$V ничего нет)." >&2
  exit 1
}

# --- инструменты из Android SDK ---
BT=""
for base in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
  [ -n "$base" ] && [ -d "$base/build-tools" ] || continue
  c="$(ls -d "$base"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
  [ -n "$c" ] && [ -x "${c}aapt2" ] && { BT="$c"; break; }
done
[ -n "$BT" ] || failed "не найден aapt2 в \$ANDROID_HOME/build-tools (задайте ANDROID_HOME)"
AAPT2="${BT}aapt2"

# --- сборка ---
GOALS=(:app:assembleFullRelease :app:assembleFullDebug :app:assembleLiteDebug)
[ "${SKIP_LINT:-0}" = 1 ] || GOALS+=(:app:lintFullRelease)
echo "== Gradle: ${GOALS[*]} (версия $V)"
./gradlew -PphoenixVersionName="$V" "${GOALS[@]}" || failed "Gradle не собрал выпуск (или lint нашёл ошибки)"

first() { ls $1 2>/dev/null | head -1; }
IN_REL="$(first "app/build/outputs/apk/full/release/*.apk")"
IN_DBG="$(first "app/build/outputs/apk/full/debug/*.apk")"
IN_LITE="$(first "app/build/outputs/apk/lite/debug/*.apk")"
[ -n "$IN_REL" ] || failed "нет app/build/outputs/apk/full/release/*.apk"
[ -n "$IN_DBG" ] || failed "нет app/build/outputs/apk/full/debug/*.apk"
[ -n "$IN_LITE" ] || failed "нет app/build/outputs/apk/lite/debug/*.apk"

# --- подпись: имена — по правилу из RELEASING.md ---
OUT_REL="$WORK/phoenix-$V.apk"
OUT_DBG="$WORK/phoenix-$V-debug.apk"
OUT_LITE="$WORK/phoenix-lite-$V-debug.apk"
echo "== Подпись full release";  bash tools/sign-release.sh "$IN_REL"  "$OUT_REL"  full || failed "подпись full release не прошла"
echo "== Подпись full debug";    bash tools/sign-release.sh "$IN_DBG"  "$OUT_DBG"  full || failed "подпись full debug не прошла"
echo "== Подпись Lite";          bash tools/sign-release.sh "$IN_LITE" "$OUT_LITE" lite || failed "подпись Lite не прошла"

# --- versionCode одинаковый, versionName без -dev ---
badging() { "$AAPT2" dump badging "$1" 2>/dev/null | grep -m1 '^package:'; }
CODES=""
for f in "$OUT_REL" "$OUT_DBG" "$OUT_LITE"; do
  line="$(badging "$f")"
  [ -n "$line" ] || failed "aapt2 не прочитал $(basename "$f")"
  code="$(echo "$line" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p")"
  name="$(echo "$line" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")"
  [ -n "$code" ] || failed "в $(basename "$f") не найден versionCode"
  [ "$name" = "$V" ] || failed "versionName в $(basename "$f") — «$name», а нужна «$V» (без -dev)"
  CODES="$CODES $code"
  echo "   $(basename "$f"): versionCode $code, versionName $name"
done
[ "$(echo $CODES | tr ' ' '\n' | sort -u | wc -l)" = 1 ] || failed "versionCode у трёх файлов разный:$CODES"

# --- суммы и строка для заметок ---
( cd "$WORK" && sha256sum "phoenix-$V.apk" "phoenix-$V-debug.apk" "phoenix-lite-$V-debug.apk" > SHA256SUMS.txt ) || failed "не удалось посчитать SHA256SUMS.txt"
FP="keys/FINGERPRINTS.txt"
[ -f "$FP" ] || failed "нет keys/FINGERPRINTS.txt"
HEX="$(sed -E 's/:([0-9a-fA-F]{2})/\1/g' "$FP" | grep -oiE '[0-9a-f]{64}' | tr 'A-F' 'a-f' | awk '!s[$0]++')"
OLD_FP="$(echo "$HEX" | sed -n 1p)"; NEW_FP="$(echo "$HEX" | sed -n 2p)"
[ -n "$OLD_FP" ] && [ -n "$NEW_FP" ] || failed "в keys/FINGERPRINTS.txt должно быть два отпечатка: прежний, затем новый"
echo "Подпись: $OLD_FP $NEW_FP" > "$WORK/NOTES_SIGNING.txt"

# --- заметки релиза: пустую строку «Подпись:» заполняем, уже заполненную не трогаем ---
NOTES="RELEASE_NOTES_$V.md"
if [ -f "$NOTES" ] && grep -qE '^Подпись:[[:space:]]*$' "$NOTES"; then
  sed -i -E "s/^Подпись:[[:space:]]*\$/Подпись: $OLD_FP $NEW_FP/" "$NOTES" && echo "== В $NOTES вписана строка «Подпись:» (прежний отпечаток первым)"
fi

# --- проверки перед выпуском ---
echo "== tools/release-check.sh --final"
bash tools/release-check.sh --final || failed "release-check --final нашёл ошибки (список выше)"

mv "$WORK" "$FINAL" || failed "не удалось переименовать dist/$V.partial"
echo
echo "Готово: dist/$V/"
ls -1 "$FINAL"
echo
echo "В релиз GitHub загрузить по порядку (сначала phoenix-$V.apk): три APK и SHA256SUMS.txt. В заметках строка:"
cat "$FINAL/NOTES_SIGNING.txt"
