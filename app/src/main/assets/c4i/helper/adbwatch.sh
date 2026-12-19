#!/usr/bin/env bash
# c4i adbwatch v1
# 用途：USB 線拔掉（UDC 狀態從 configured 變成 not attached）時，重跑一次 ADB 設定流程，
#       等同在 C4 設定裡把 ADB 關掉再打開，讓下一台主機（手機或電腦）連到乾淨的 adbd。
# 只在 AdbEnabled=1 時動作；連線中、USB 休眠（suspended）時不動作；兩次重啟至少間隔 10 秒。
# 以 root 執行（由 systemd-run 啟動）。

UDC_STATE="${C4I_UDC_STATE:-$(ls -d /sys/class/udc/*/state 2>/dev/null | head -1)}"
ADB_PARAM="${C4I_ADB_PARAM:-/data/params/d/AdbEnabled}"
LOG="${C4I_LOG:-/data/c4i/helper/adbwatch.log}"
RESTART_CMD="${C4I_RESTART_CMD:-systemctl start adb-param-watcher.service}"
POLL="${C4I_POLL:-1}"
DEBOUNCE="${C4I_DEBOUNCE:-2}"
MIN_GAP="${C4I_MIN_GAP:-10}"

log() {
  mkdir -p "$(dirname "$LOG")"
  # 日誌超過 256 KB 就只留後半
  if [ -f "$LOG" ] && [ "$(stat -c %s "$LOG" 2>/dev/null || echo 0)" -gt 262144 ]; then
    tail -c 131072 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
  fi
  echo "$(date -u +%FT%TZ) $*" >> "$LOG"
}

read_state() { cat "$UDC_STATE" 2>/dev/null || echo missing; }

[ -n "$UDC_STATE" ] || { log "找不到 /sys/class/udc/*/state，結束"; exit 1; }
log "啟動：監看 $UDC_STATE"

prev="$(read_state)"
last_restart=0
while true; do
  cur="$(read_state)"
  if [ "$cur" != "$prev" ]; then
    log "狀態 $prev -> $cur"
    if [ "$prev" = "configured" ] && [ "$cur" = "not attached" ]; then
      sleep "$DEBOUNCE"
      cur="$(read_state)"
      now=$(date +%s)
      if [ "$cur" != "not attached" ]; then
        log "去抖動後狀態為 $cur，不重啟"
      elif [ "$(cat "$ADB_PARAM" 2>/dev/null)" != "1" ]; then
        log "AdbEnabled 不是 1，不重啟"
      elif [ $((now - last_restart)) -lt "$MIN_GAP" ]; then
        log "距上次重啟不到 ${MIN_GAP} 秒，略過"
      else
        log "USB 已拔除，重跑 ADB 設定：$RESTART_CMD"
        $RESTART_CMD >> "$LOG" 2>&1 || log "重啟指令失敗（$?）"
        last_restart=$now
      fi
    fi
    prev="$cur"
  fi
  sleep "$POLL"
done
