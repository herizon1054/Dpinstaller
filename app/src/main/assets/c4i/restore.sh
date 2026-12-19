#!/usr/bin/env bash
# c4i restore.sh v3（v0.12：重複送出時不改狀態；v0.14：AGNOS 刷寫等工作在跑時不還原、不改狀態）— 把 /data/c4i/backup/ 裡的一份備份換回 /data/openpilot（設計文件 v0.2 第 9.5 節）。
# 用法：systemd-run --unit=c4i-restore --collect /bin/bash /data/c4i/restore.sh <備份名稱>
# 只做搬移，不重開機（重開機由 App 在使用者確認後另外送出）。
set -uo pipefail
NAME="${1:?用法：restore.sh openpilot-<時間>}"
HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
source "$HERE/common.sh"
LOG=$C4I/install.log
STATE=$C4I/state
OP=$C4I_DATA/openpilot
state() { write_state "$STATE" "$@"; echo "[$(date -u +%FT%TZ)] STATE $*"; }
fail()  { state "FAILED RESTORE $1"; echo "FAILED: $1"; exit 1; }
exec >>"$LOG" 2>&1
echo "==== c4i restore $(date -u +%FT%TZ) $NAME"

case "$NAME" in openpilot-*) ;; *) fail "備份名稱不正確：$NAME";; esac
case "$NAME" in */*|*..*) fail "備份名稱不正確：$NAME";; esac
# v0.14：AGNOS 刷寫、切換、清槽、下載還在跑 → 不還原，也不改狀態檔（App 那邊也會先擋）
if busy=$(c4i_busy_unit c4i-agnos c4i-switch c4i-slotclear c4i-install); then
  echo "$busy 還在跑，不還原，狀態不變"; exit 5
fi
SRC=$C4I/backup/$NAME
if [ ! -d "$SRC" ]; then
  # v0.12：剛剛已經還原過這份（例如按鈕送了兩次）→ 什麼都不做、不改狀態檔
  read -r cur _ < "$STATE" 2>/dev/null || cur=""
  case "$cur" in RESTORE|RESTORED) echo "這份備份已經還原過（狀態：$cur），不重複執行"; exit 3;; esac
  fail "找不到備份 $SRC"
fi
[ "$(cat "$C4I_PARAMS/IsOnroad" 2>/dev/null)" = 1 ] && fail "裝置在 onroad 狀態"

state "RESTORE 0 停止 openpilot"
${C4I_STOP_CMD:-systemctl stop comma} || echo "停止 comma 服務回傳 $?（繼續）"
mountpoint -q "$C4I_DATA/safe_staging/merged" 2>/dev/null && umount -l "$C4I_DATA/safe_staging/merged"
state "RESTORE 50 換回備份"
if [ -e "$OP" ]; then mv "$OP" "$C4I/backup/openpilot-replaced-$(ts_utc)" || fail "無法移開目前的 /data/openpilot"; fi
mv "$SRC" "$OP" || fail "搬回備份失敗"
[ -f "$SRC.continue.sh" ] && cp -p "$SRC.continue.sh" "$C4I_DATA/continue.sh" && rm -f "$SRC.continue.sh"
rm -rf "$C4I_DATA/safe_staging"
rm -f "$C4I_DATA/.openpilot_cache"
sync
c4i_boot_id > "$C4I/state.bootid" 2>/dev/null
state "RESTORED 100 已還原 $NAME，等待重開機"
