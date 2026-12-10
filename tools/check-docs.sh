#!/usr/bin/env bash
# Сверка ARCHITECTURE.md с кодом.
# 1) каждый файл .kt из таблицы должен существовать (ошибка);
# 2) объекты и классы с именами *Gate, *Guard, *Store, *Decision, *Quarantine* должны быть упомянуты в таблице (предупреждение;
#    с STRICT=1 тоже ошибка). Это защита от второго NetFlap: новое «кто решает» без записи в карте.
set -u
cd "$(dirname "$0")/.."
SRC=app/src/main/java/com/phoenix/app
fail=0
for f in $(grep -oE '`[A-Za-z0-9_]+\.kt`' ARCHITECTURE.md | tr -d '`' | sort -u); do
  [ -f "$SRC/$f" ] || { echo "ОШИБКА: $f есть в ARCHITECTURE.md, но файла нет"; fail=1; }
done
warn=0
for n in $(grep -hoE '^(internal )?(object|class) [A-Za-z0-9_]*(Gate|Guard|Store|Decision|Quarantine)[A-Za-z0-9_]*' $SRC/*.kt | awk '{print $NF}' | sort -u); do
  grep -qw "$n" ARCHITECTURE.md || { echo "нет в карте: $n"; warn=1; }
done
[ "$warn" = 1 ] && echo "(предупреждения: добавь строку в ARCHITECTURE.md или реши, что это не «кто решает»)"
[ "$fail" = 0 ] && [ "${STRICT:-0}" = 1 ] && [ "$warn" = 1 ] && fail=1
# 3) версия в CLAUDE.md («Текущая версия X (versionCode N)») совпадает с app/build.gradle.kts, и раздел «В работе (после X)» назван по ней
GR=app/build.gradle.kts
VN=$(grep -oP 'versionName = "\K[0-9][0-9.]*' "$GR" | head -1)
VC=$(grep -oP 'versionCode = .*\?: \K[0-9]+' "$GR" | head -1)
CL=$(grep -m1 -oP 'Текущая версия \K[0-9][0-9.]* \(versionCode [0-9]+\)' CLAUDE.md || true)
if [ -z "$CL" ]; then
  echo "ОШИБКА: в CLAUDE.md нет строки «Текущая версия X (versionCode N)»"; fail=1
elif [ "$CL" != "$VN (versionCode $VC)" ]; then
  echo "ОШИБКА: CLAUDE.md говорит «$CL», а app/build.gradle.kts — $VN (versionCode $VC)"; fail=1
elif ! grep -q "В работе (после $VN)" CLAUDE.md; then
  echo "ОШИБКА: в CLAUDE.md раздел CHANGELOG назван не «В работе (после $VN)»"; fail=1
else
  echo "CLAUDE.md: версия $VN (versionCode $VC) совпадает с gradle"
fi
[ "$fail" = 0 ] && echo "check-docs: ок"
exit $fail
