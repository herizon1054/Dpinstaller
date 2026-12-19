#!/usr/bin/env bash
# c4i switch.sh v3（v0.12：逐步狀態、擋下時不改狀態；v0.14：AGNOS 刷寫中不切換）— 用下載好的暫存目錄換掉 /data/openpilot（設計文件 v0.2 第 9.3 節）。
# 會停掉 openpilot，所以只在使用者於 App 按下「切換」並確認後才執行：
#   systemd-run --unit=c4i-switch --collect /bin/bash /data/c4i/switch.sh /data/c4i/switch.env
# switch.env 定義：CONTINUE_MODE=official|adbwatch（adbwatch = 第 7.4 節等級 2，開機自動啟動 adbwatch）
set -uo pipefail
ENV_FILE="${1:-}"
CONTINUE_MODE=official
# shellcheck disable=SC1090
[ -n "$ENV_FILE" ] && source "$ENV_FILE"
HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
source "$HERE/common.sh"
LOG=$C4I/install.log
STATE=$C4I/state
OP=$C4I_DATA/openpilot
STAGE=$C4I/stage/openpilot
state() { write_state "$STATE" "$@"; echo "[$(date -u +%FT%TZ)] STATE $*"; }
fail()  { state "FAILED $1 $2"; echo "FAILED: $2"; exit 1; }
exec >>"$LOG" 2>&1
echo "==== c4i switch $(date -u +%FT%TZ) mode=$CONTINUE_MODE"

# v0.12：不是 READY（例如已經切換過、按鈕被按兩次）→ 什麼都不做、也不改狀態檔
read -r cur _ < "$STATE" 2>/dev/null || cur=""
if [ "$cur" != READY ]; then echo "狀態不是 READY（目前：${cur:-無}），不切換，狀態不變"; exit 3; fi
# v0.12：沒熄火 / 不是 offroad → 狀態維持 READY（之後還能再按切換），附上原因
blocked() { state "READY 100 未切換：$1"; echo "未切換：$1"; exit 4; }
[ "$(cat "$C4I_PARAMS/IsOnroad" 2>/dev/null)" = 1 ] && blocked "裝置在 onroad（行駛中），請熄火後再切換"
offroad="$(cat "$C4I_PARAMS/IsOffroad" 2>/dev/null)"
[ -n "$offroad" ] && [ "$offroad" != 1 ] && blocked "裝置不是 offroad（IsOffroad=$offroad），請熄火後再切換"
# v0.14：AGNOS 還在刷寫或清槽中 → 不切換（狀態維持 READY）
if busy=$(c4i_busy_unit c4i-agnos c4i-slotclear); then
  case "$busy" in c4i-agnos) blocked "AGNOS 還在刷寫備用槽，刷完再切換";; *) blocked "還在清除舊 AGNOS 槽，完成再切換";; esac
fi
[ -x "$STAGE/launch_openpilot.sh" ] || fail SWITCHCHECK "暫存目錄不完整，沒有改任何東西"

state "SWITCH 10 停止 openpilot"
${C4I_STOP_CMD:-systemctl stop comma} || echo "停止 comma 服務回傳 $?（繼續）"
mountpoint -q "$C4I_DATA/safe_staging/merged" 2>/dev/null && umount -l "$C4I_DATA/safe_staging/merged"

state "SWITCH 35 備份目前版本"
mkdir -p "$C4I/backup"
BK=$C4I/backup/openpilot-$(ts_utc)
if [ -e "$OP" ]; then
  mv "$OP" "$BK" || fail SWITCH "備份失敗（舊版沒動）"
  [ -f "$C4I_DATA/continue.sh" ] && cp -p "$C4I_DATA/continue.sh" "$BK.continue.sh"
  echo "舊版備份到 $BK"
fi

state "SWITCH 60 換上新版"
if ! mv "$STAGE" "$OP"; then
  [ -e "$BK" ] && mv "$BK" "$OP"
  fail SWITCH "切換失敗，已還原舊版"
fi
rm -rf "$C4I_DATA/safe_staging"        # 舊 fork 的更新暫存，與新版無關
rm -f "$C4I_DATA/.openpilot_cache"

state "SWITCH 80 寫入開機腳本"
if [ "$CONTINUE_MODE" = adbwatch ]; then
  cat > "$C4I_DATA/continue.sh.new" <<'CONT'
#!/usr/bin/env bash

# c4i: USB 拔線時自動重設 ADB（tw.c4tools 安裝器加入；刪掉這段不影響 openpilot）
if [ -x /data/c4i/helper/adbwatch.sh ] && ! systemctl is-active -q c4i-adbwatch; then
  sudo systemd-run --unit=c4i-adbwatch --collect -p Nice=19 /data/c4i/helper/adbwatch.sh >/dev/null 2>&1 || true
fi

cd /data/openpilot
exec ./launch_openpilot.sh
CONT
else
  printf '#!/usr/bin/env bash\n\ncd /data/openpilot\nexec ./launch_openpilot.sh\n' > "$C4I_DATA/continue.sh.new"
fi
chmod +x "$C4I_DATA/continue.sh.new"
[ -n "$C4I_RUN_AS" ] && chown "$C4I_RUN_AS:$C4I_RUN_AS" "$C4I_DATA/continue.sh.new"
mv -f "$C4I_DATA/continue.sh.new" "$C4I_DATA/continue.sh" || fail SWITCH "寫入 continue.sh 失敗"
state "SWITCH 95 寫入磁碟"
sync
c4i_boot_id > "$C4I/state.bootid" 2>/dev/null
state "SWITCHED 100 已切換，等待重開機"
