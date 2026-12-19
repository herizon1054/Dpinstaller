#!/usr/bin/env bash
# c4i_slot_clear.sh v1（v0.6 新增）— 清除 C4 上「舊的 AGNOS 槽」（目前沒在用的那一個 A/B 槽）。
# 由手機 App 推送到 /data/c4i/，只有在使用者看過警告、按下寫著「清除 _x」的按鈕後才會啟動（v0.7 起不用打字）：
#   /data/c4i/c4i_launch.sh c4i-slotclear 256M -- /bin/bash /data/c4i/c4i_slot_clear.sh /data/c4i/slotclear.env
# slotclear.env 定義：
#   SPARE=_a|_b          App 畫面上顯示、使用者確認的「要清除的槽」
#   CONFIRM_TEXT=…       使用者打的字，必須等於「清除 $SPARE」
#   SEEN_CUR_VER=…       App 畫面上顯示的「目前開機的 AGNOS 版本」，必須和現在的 /VERSION 一樣
#   WIPE_BOOT=0|1        另外把 boot$SPARE 整個寫 0（預設 0）
#
# 做的事（全部在 C4 這邊重新檢查，不相信 App 傳來的結論）：
#   1. 沒有其他安裝器工作在跑、不是 onroad。
#   2. c4i_agnos_check.py spareinfo（唯讀）：/proc/cmdline 和 abctl 的開機槽一致、目前的槽在 GPT 是預設槽、
#      已確認開機成功、沒被標成不可開機；另一個槽不是預設槽。另一個槽必須等於 SPARE。
#   3. 用 AGNOS 自己的 abctl --set_unbootable 把另一個槽的 boot 標成「不可開機」（只改 GPT 屬性，不動資料）。
#      之後重讀 GPT：另一個槽必須是 unbootable=1，而且目前的槽屬性一個位元都沒變，否則停下。
#   4. 只有 WIPE_BOOT=1 才把 boot$SPARE 寫 0，寫完逐位元組比對。
# 不碰：目前開機的槽、任何 system 分割區、xbl / xbl_config / abl / aop / devcfg（開機鏈韌體）、/data。
# 不會重開機、不會切槽。
set -u
ENV_FILE="${1:-/data/c4i/slotclear.env}"
# shellcheck disable=SC1090
source "$ENV_FILE"
: "${SPARE:=}" "${CONFIRM_TEXT:=}" "${SEEN_CUR_VER:=}" "${WIPE_BOOT:=0}"

HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
source "$HERE/common.sh"
LOG=$C4I/agnos.log
STATE=$C4I/slotclear.state
CHECK=$C4I/c4i_agnos_check.py
SLOTS=$C4I/slots.txt
log()   { echo "[$(date -u +%FT%TZ)] $*" >> "$LOG"; }
state() { write_state "$STATE" "$1 ${2:-}"; echo "[$(date -u +%FT%TZ)] SLOTCLEAR $1 ${2:-}" >> "$LOG"; }
fail()  { state FAILED "$1"; exit 1; }
cleanup() { rm -rf "${C4I_RUNTIME_UNIT_DIR:-/run/systemd/system}/c4i-slotclear.service.d" 2>/dev/null; }
trap cleanup EXIT
ABCTL=${C4I_ABCTL:-abctl}
slot_line() { printf '%s\n' "$1" | grep "^SLOT boot$2 " | head -1; }

state CHECK
log "==== 清除舊 AGNOS 槽：要求 SPARE=$SPARE WIPE_BOOT=$WIPE_BOOT ===="
[ -f "$CHECK" ] || fail "找不到 $CHECK"
for u in c4i-install c4i-switch c4i-agnos c4i-restore c4i-devcheck; do
  ${C4I_SYSTEMCTL:-systemctl} is-active -q "$u" 2>/dev/null && fail "裝置上還有安裝器工作在跑（$u），沒有改任何東西"
done
[ "$(cat "$C4I_PARAMS/IsOnroad" 2>/dev/null)" = 1 ] && fail "裝置在 onroad 狀態，沒有改任何東西"
case "$SPARE" in _a|_b) ;; *) fail "要清除的槽不正確（$SPARE），沒有改任何東西";; esac
[ "$CONFIRM_TEXT" = "清除 $SPARE" ] || fail "沒有正確的確認，沒有改任何東西"

CUR=$($ABCTL --boot_slot 2>>"$LOG" | tr -d '[:space:]')
info=$(python3 -I "$CHECK" spareinfo "$CUR" 2>&1); rc=$?
printf '%s\n' "$info" >> "$LOG"
why=$(printf '%s\n' "$info" | sed -n 's/^RESULT REFUSE //p' | head -1)
[ "$rc" = 6 ] && fail "拒絕：$why；沒有改任何東西"
[ "$rc" = 0 ] || fail "無法判斷槽狀態（見 agnos.log），沒有改任何東西"
sp=$(printf '%s\n' "$info" | sed -n 's/^SPARE //p' | head -1)
[ "$sp" = "$SPARE" ] || fail "裝置判斷的舊槽是 $sp，和確認畫面上的 $SPARE 不一樣，沒有改任何東西"
[ "$(cat "$C4I_VERSION_FILE" 2>/dev/null)" = "$SEEN_CUR_VER" ] || fail "目前的 AGNOS 版本和確認畫面上的不一樣，沒有改任何東西"
# v0.19：已經不可開機又沒勾寫 0 → 不重做（10:13 實測：清完又按了一次）
if [ "$WIPE_BOOT" != 1 ] && printf '%s\n' "$info" | grep -qx 'ALREADY 1'; then
  state DONE "$SPARE 本來就是不可開機，沒有變更；目前的 $CUR 沒動"
  exit 0
fi
before=$(python3 -I "$CHECK" slots "$CUR" 2>&1)
printf '%s\n' "$before" > "$SLOTS"
cur_before=$(slot_line "$before" "$CUR")
[ -n "$cur_before" ] || fail "讀不到 GPT 槽狀態，沒有改任何東西"
log "清除前槽狀態：$(sed -n 's/^SUMMARY //p' "$SLOTS" | head -1)"
idx=0; [ "$SPARE" = _b ] && idx=1

# 3. 標成不可開機（AGNOS 自己的 abctl，只改 boot$SPARE 的 GPT 屬性）
state MARK "$SPARE"
$ABCTL --set_unbootable "$idx" >> "$LOG" 2>&1
after=$(python3 -I "$CHECK" slots "$CUR" 2>&1)
printf '%s\n' "$after" > "$SLOTS"
printf '%s\n' "$after" >> "$LOG"
cur_after=$(slot_line "$after" "$CUR")
sp_after=$(slot_line "$after" "$SPARE")
if [ "$cur_after" != "$cur_before" ]; then
  fail "警告：目前開機的 $CUR 的 GPT 屬性變了（之前：${cur_before#SLOT }；現在：${cur_after#SLOT }）。請先不要重開機，儲存報告"
fi
case "$sp_after" in
  *" active=0 "*"unbootable=1"*) log "$SPARE 已標成不可開機" ;;
  *) fail "abctl 沒有把 $SPARE 標成不可開機（這版 AGNOS 的 abctl 可能不支援 --set_unbootable）；GPT 和分割區都沒變" ;;
esac

# 4. 選項：把 boot$SPARE 寫 0
if [ "$WIPE_BOOT" = 1 ]; then
  state WIPE "boot$SPARE"
  set -- $(printf '%s\n' "$info" | sed -n 's/^BOOTDEV //p' | head -1)
  dev=${1:-}; size=${2:-0}
  bdir=${C4I_BOOTDEV_DIR:-/dev/disk/by-partlabel}
  [ "$dev" = "$bdir/boot$SPARE" ] || fail "boot 分割區路徑不對（$dev），沒有寫 0；$SPARE 已標成不可開機"
  [ "$(readlink -f "$dev")" != "$(readlink -f "$bdir/boot$CUR")" ] || fail "boot$SPARE 和 boot$CUR 指到同一個裝置，沒有寫 0"
  case "$size" in ''|*[!0-9]*) fail "讀不到 boot$SPARE 的大小，沒有寫 0；$SPARE 已標成不可開機";; esac
  { [ "$size" -ge 1048576 ] && [ "$size" -le 268435456 ] && [ $((size % 1048576)) = 0 ]; } \
    || fail "boot$SPARE 的大小不合理（$size bytes），沒有寫 0；$SPARE 已標成不可開機"
  grep -q "^$(readlink -f "$dev") " /proc/mounts 2>/dev/null && fail "boot$SPARE 正在被掛載，沒有寫 0"
  dd if=/dev/zero of="$dev" bs=1M count=$((size / 1048576)) conv=fsync,notrunc status=none 2>>"$LOG" \
    || fail "寫 0 到 boot$SPARE 失敗（$SPARE 已標成不可開機，目前的槽沒動）"
  cmp -s -n "$size" "$dev" /dev/zero || fail "boot$SPARE 寫 0 後比對不符（$SPARE 已標成不可開機，目前的槽沒動）"
  log "boot$SPARE 已全部寫 0（$size bytes，比對通過）"
  final=$(python3 -I "$CHECK" slots "$CUR" 2>&1)
  printf '%s\n' "$final" > "$SLOTS"
  [ "$(slot_line "$final" "$CUR")" = "$cur_before" ] || fail "警告：目前開機的 $CUR 的 GPT 屬性變了。請先不要重開機，儲存報告"
  state DONE "$SPARE 已標成不可開機，boot$SPARE 已清空；目前的 $CUR 沒動"
else
  state DONE "$SPARE 已標成不可開機；目前的 $CUR 沒動"
fi
log "清除後槽狀態：$(sed -n 's/^SUMMARY //p' "$SLOTS" | head -1)"
