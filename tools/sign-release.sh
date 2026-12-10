#!/usr/bin/env bash
# Подпись APK Phoenix: full — старым ключом + новым с родословной (схема v3), lite — только новым.
# Запуск:  bash tools/sign-release.sh <вход.apk> <выход.apk> <full|lite>
# Ключи и пароли берутся из keystore.properties (в корне проекта, вне git) или из переменных окружения; в аргументы и в вывод не попадают.
#   старый ключ (debug):  storeFile, storePassword, keyAlias, keyPassword          | PHOENIX_KEYSTORE, PHOENIX_STORE_PASSWORD, PHOENIX_KEY_ALIAS, PHOENIX_KEY_PASSWORD
#   новый ключ:           newStoreFile, newStorePassword, newKeyAlias, newKeyPassword | PHOENIX_NEW_KEYSTORE, PHOENIX_NEW_STORE_PASSWORD, PHOENIX_NEW_KEY_ALIAS, PHOENIX_NEW_KEY_PASSWORD
# Алиас нового ключа по умолчанию phoenix, алиас старого — androiddebugkey; пароль ключа по умолчанию равен паролю хранилища.
# Проверка full: в verify есть новый ключ и нет чужих; в `apksigner lineage` оба ключа, старый первым, у старого rollback = false и permission = true.
# Вход должен быть уже выровнен (zipalign): сборки Gradle такие и есть.
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
die() { echo "ОШИБКА: $*" >&2; exit 1; }

[ "$#" -eq 3 ] || die "нужно три аргумента: <вход.apk> <выход.apk> <full|lite>"
IN="$1"; OUT="$2"; KIND="$3"
case "$KIND" in full|lite) ;; *) die "третий аргумент — full или lite, получено «$KIND»" ;; esac
[ -f "$IN" ] || die "нет входного файла $IN"
[ "$IN" != "$OUT" ] || die "входной и выходной файл должны различаться"

LINEAGE="$ROOT/keys/phoenix.lineage"
FPRINTS="$ROOT/keys/FINGERPRINTS.txt"
[ -f "$FPRINTS" ] || die "нет keys/FINGERPRINTS.txt (публичный файл с отпечатками, лежит в проекте)"
[ "$KIND" = lite ] || [ -f "$LINEAGE" ] || die "нет keys/phoenix.lineage (публичная родословная, лежит в проекте)"

# --- apksigner: последняя версия build-tools ---
APKSIGNER=""
for base in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
  [ -n "$base" ] && [ -d "$base/build-tools" ] || continue
  cand="$(ls -d "$base"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
  [ -n "$cand" ] && [ -x "${cand}apksigner" ] && { APKSIGNER="${cand}apksigner"; break; }
done
[ -n "$APKSIGNER" ] || APKSIGNER="$(command -v apksigner 2>/dev/null || true)"
[ -n "$APKSIGNER" ] || die "не найден apksigner: задайте ANDROID_HOME (нужен каталог build-tools)"

# --- значения из keystore.properties или окружения (значения не печатаются) ---
PROPS="$ROOT/keystore.properties"
prop() { [ -f "$PROPS" ] || return 0; grep -m1 "^$1=" "$PROPS" | cut -d= -f2- | tr -d '\r'; }
pick() { local v; v="$(prop "$1")"; [ -n "$v" ] || v="${!2:-}"; printf '%s' "$v"; }

NEW_FILE="$(pick newStoreFile PHOENIX_NEW_KEYSTORE)"
NEW_PASS="$(pick newStorePassword PHOENIX_NEW_STORE_PASSWORD)"
NEW_ALIAS="$(pick newKeyAlias PHOENIX_NEW_KEY_ALIAS)"; [ -n "$NEW_ALIAS" ] || NEW_ALIAS="phoenix"
NEW_KPASS="$(pick newKeyPassword PHOENIX_NEW_KEY_PASSWORD)"; [ -n "$NEW_KPASS" ] || NEW_KPASS="$NEW_PASS"
[ -n "$NEW_FILE" ] || die "не задан файл нового ключа (newStoreFile в keystore.properties или PHOENIX_NEW_KEYSTORE)"
[ -f "$NEW_FILE" ] || die "файл нового ключа, указанный в newStoreFile / PHOENIX_NEW_KEYSTORE, не найден"
[ -n "$NEW_PASS" ] || die "не задан пароль нового ключа (newStorePassword в keystore.properties или PHOENIX_NEW_STORE_PASSWORD)"

if [ "$KIND" = full ]; then
  OLD_FILE="$(pick storeFile PHOENIX_KEYSTORE)"
  OLD_PASS="$(pick storePassword PHOENIX_STORE_PASSWORD)"
  OLD_ALIAS="$(pick keyAlias PHOENIX_KEY_ALIAS)"; [ -n "$OLD_ALIAS" ] || OLD_ALIAS="androiddebugkey"
  OLD_KPASS="$(pick keyPassword PHOENIX_KEY_PASSWORD)"; [ -n "$OLD_KPASS" ] || OLD_KPASS="$OLD_PASS"
  [ -n "$OLD_FILE" ] || die "не задан файл старого ключа (storeFile в keystore.properties или PHOENIX_KEYSTORE)"
  [ -f "$OLD_FILE" ] || die "файл старого ключа, указанный в storeFile / PHOENIX_KEYSTORE, не найден"
  [ -n "$OLD_PASS" ] || die "не задан пароль старого ключа (storePassword в keystore.properties или PHOENIX_STORE_PASSWORD)"
fi

# пароли передаются apksigner через окружение (env:), а не аргументами
export PHX_NEW_PASS="$NEW_PASS" PHX_NEW_KPASS="$NEW_KPASS"
rm -f "$OUT" "$OUT.idsig"
if [ "$KIND" = full ]; then
  export PHX_OLD_PASS="$OLD_PASS" PHX_OLD_KPASS="$OLD_KPASS"
  "$APKSIGNER" sign \
    --ks "$OLD_FILE" --ks-key-alias "$OLD_ALIAS" --ks-pass env:PHX_OLD_PASS --key-pass env:PHX_OLD_KPASS \
    --next-signer \
    --ks "$NEW_FILE" --ks-key-alias "$NEW_ALIAS" --ks-pass env:PHX_NEW_PASS --key-pass env:PHX_NEW_KPASS \
    --lineage "$LINEAGE" --rotation-min-sdk-version 28 \
    --v3-signing-enabled true --v4-signing-enabled false \
    --out "$OUT" "$IN" || die "apksigner sign не отработал (проверьте пароли и алиасы в keystore.properties)"
else
  "$APKSIGNER" sign \
    --ks "$NEW_FILE" --ks-key-alias "$NEW_ALIAS" --ks-pass env:PHX_NEW_PASS --key-pass env:PHX_NEW_KPASS \
    --v3-signing-enabled true --v4-signing-enabled false \
    --out "$OUT" "$IN" || die "apksigner sign не отработал (проверьте пароль и алиас нового ключа)"
fi
unset PHX_NEW_PASS PHX_NEW_KPASS PHX_OLD_PASS PHX_OLD_KPASS
rm -f "$OUT.idsig"

# --- проверка результата ---
REPORT="$("$APKSIGNER" verify -v --print-certs "$OUT" 2>&1)" || { echo "$REPORT" >&2; rm -f "$OUT"; die "apksigner verify не принял подписанный файл"; }
echo "$REPORT" | grep -E "^Verified|certificate SHA-256 digest" | sed -E 's/^(.*SHA-256 digest: )(.*)$/\1\2/'

fail() { rm -f "$OUT"; die "$*"; }
echo "$REPORT" | grep -qE "Verified using v3 scheme \(APK Signature Scheme v3\): true" || fail "в подписи нет схемы v3"

norm() { tr 'A-F' 'a-f' | tr -d ': ' ; }
KNOWN="$(sed -E 's/:([0-9a-fA-F]{2})/\1/g' "$FPRINTS" | grep -oiE '[0-9a-f]{64}' | tr 'A-F' 'a-f' | awk '!s[$0]++')"
OLD_FP="$(echo "$KNOWN" | sed -n 1p)"; NEW_FP="$(echo "$KNOWN" | sed -n 2p)"
[ -n "$OLD_FP" ] && [ -n "$NEW_FP" ] || fail "в keys/FINGERPRINTS.txt должно быть два отпечатка SHA-256: старого ключа, затем нового"
SEEN="$(echo "$REPORT" | grep -oE 'certificate SHA-256 digest: [0-9a-fA-F:]+' | sed 's/.*: //' | norm | sort -u)"
[ -n "$SEEN" ] || fail "в выводе проверки нет отпечатков подписи"
for fp in $SEEN; do
  echo "$KNOWN" | grep -qx "$fp" || fail "отпечаток подписи $fp не значится в keys/FINGERPRINTS.txt"
done
if [ "$KIND" = full ]; then
  # verify для APK с родословной обычно показывает только текущий (новый) ключ; прежний виден в родословной. Старый ключ и в verify — не ошибка.
  echo "$SEEN" | grep -qx "$NEW_FP" || fail "у full в подписи нет отпечатка нового ключа"
  LIN="$("$APKSIGNER" lineage --in "$OUT" -v --print-certs 2>&1)" || { echo "$LIN" >&2; fail "apksigner lineage не прочитал родословную из подписанного файла"; }
  LFP="$(echo "$LIN" | grep -oE 'certificate SHA-256 digest: [0-9a-fA-F:]+' | sed 's/.*: //' | norm)"
  [ "$(echo "$LFP" | sed -n 1p)" = "$OLD_FP" ] || fail "в родословной первым должен идти старый ключ (отпечаток из keys/FINGERPRINTS.txt)"
  [ "$(echo "$LFP" | sed -n 2p)" = "$NEW_FP" ] || fail "в родословной вторым должен идти новый ключ"
  for fp in $LFP; do echo "$KNOWN" | grep -qx "$fp" || fail "в родословной есть отпечаток $fp, которого нет в keys/FINGERPRINTS.txt"; done
  # возможности старого ключа (первый блок «Signer #1»): откат на подпись старым ключом запрещён
  ROLL="$(echo "$LIN" | awk '/Signer #2/{exit} /Has rollback capability/{print $NF; exit}')"
  case "$ROLL" in
    false) ;;
    true) fail "у старого ключа в родословной rollback capability: true, должно быть false" ;;
    *) echo "ВНИМАНИЕ: apksigner не вывел «Has rollback capability», rollback старого ключа не проверен (проверьте вручную: apksigner lineage --in <apk> -v --print-certs)" >&2 ;;
  esac
  # право PERMISSION у старого ключа: AndroidX объявляет разрешения уровня «подпись» (DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION);
  # при permission: false установка поверх падает с INSTALL_FAILED_DUPLICATE_PERMISSION (ошибка родословной, 05.12.2026)
  PERM="$(echo "$LIN" | awk '/Signer #2/{exit} /Has permission capability/{print $NF; exit}')"
  case "$PERM" in
    true) ;;
    false) fail "у старого ключа в родословной permission capability: false — установка поверх 3.9.69 упадёт с INSTALL_FAILED_DUPLICATE_PERMISSION (разрешения AndroidX уровня signature). Пересоздайте родословную с --set-permission true (docs/KEY_ROTATION.md)" ;;
    *) fail "apksigner не вывел «Has permission capability» у старого ключа: проверить право PERMISSION нельзя (apksigner lineage --in <apk> -v --print-certs)" ;;
  esac
else
  echo "$SEEN" | grep -qx "$NEW_FP" || fail "у lite нет отпечатка нового ключа"
  ! echo "$SEEN" | grep -qx "$OLD_FP" || fail "lite подписан и старым ключом: должен быть только новый"
fi
echo "Подписано ($KIND): $OUT"
