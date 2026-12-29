#!/usr/bin/env bash
# c4i_agnos_flash.sh v8 — 把「要安裝的 fork」需要的 AGNOS 刷到 C4 的「另一個槽」（不切槽）。
#   v4：進階降版（預設拒絕，需 ALLOW_DOWNGRADE、確認文字（按鈕上的字）、devcheck SUPPORTED）
#   v5（v0.4）：在 c4i.slice 跑、解除每個服務 128M 的上限並在開始前確認；可選擇刷寫期間暫停 openpilot；
#       降版時拒絕「刷寫時會自己改 manifest」的 agnos.py（dplcc）；失敗訊息改成真的讀 GPT 槽狀態。
#   v6（v0.5）：認得 dplcc 那種「依機型從 agnos_tici.json 換 abl/boot」的寫法時，照它的規則算出這台
#       實際會刷的 manifest（/data/c4i/agnos.effective.json），檢查、刷寫、驗證都用這一份；
#       刷寫前再確認「目前的 /data/openpilot」不會讓 fork 的 agnos.py 換成別的內容，不一樣就不寫。
#       不認得的改寫方式仍然和 v0.4 一樣：降版拒絕。
#   v7（v0.10）：刷寫期間一律暫停 openpilot（PAUSE_OPENPILOT 預設 1，App 也一律送 1），結束（成功或失敗）一定重新啟動。
#   v8（v0.32）：認得 dp1.0 新版（只有 tici 換 abl/boot、讀不到清單就停止不刷）。這種寫法改用
#       「c4i_agnos_check.py flash」照算好的 $EFF 刷，不讀目前的 /data/openpilot（舊版沒有 agnos_tici.json 時 C3 會刷不了）。
# 設計文件 v0.2 第 15 節。由手機 App 推送到 /data/c4i/，用 c4i_launch.sh 執行：
#   /data/c4i/c4i_launch.sh c4i-agnos 1536M -p Nice=10 -- /bin/bash /data/c4i/c4i_agnos_flash.sh /data/c4i/agnos.env
# agnos.env 定義：
#   STAGE=…（可省略，預設 /data/c4i/stage/openpilot）已下載好的 fork 目錄（第 9.2 節的產物）
#   MODE=auto|force                   auto：版本相同就跳過；force：版本相同也重刷（之後切槽由 switch 階段做）
#   USE_PROXY=1|0  PROXY_PORT=18080   經手機上網時用
#   PAUSE_OPENPILOT=1|0                （v0.4 起；v0.10 預設 1）刷寫期間停掉 openpilot（comma.service），結束時一定重新啟動
#   NEED_MEM_MB=1024                   （v0.4）這個工作至少要有的記憶體上限，不夠就不刷
# 本腳本「不會」執行 abctl --set_active、agnos.py --swap、agnos.py --verify、reboot。
# 目前使用中的槽完全不碰；失敗時只有另一個槽是半成品，而它已被 agnos.py 標成不可開機。
set -u
ENV_FILE="${1:-/data/c4i/agnos.env}"
# shellcheck disable=SC1090
source "$ENV_FILE"
: "${MODE:=auto}" "${USE_PROXY:=0}" "${PROXY_PORT:=18080}" "${PAUSE_OPENPILOT:=1}" "${NEED_MEM_MB:=1024}"

HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
source "$HERE/common.sh"
STAGE="${STAGE:-$C4I/stage/openpilot}"
LOG=$C4I/agnos.log
STATE=$C4I/agnos.state
CHECK=$C4I/c4i_agnos_check.py
SLOTS=$C4I/slots.txt
log()   { echo "[$(date -u +%FT%TZ)] $*" >> "$LOG"; }
state() { printf '%s %s\n' "$1" "${2:-}" > "$STATE.tmp" && mv "$STATE.tmp" "$STATE"; echo "[$(date -u +%FT%TZ)] STATE $1 ${2:-}" >> "$LOG"; }
fail()  { state FAILED "$1"; exit 1; }
# v0.4：唯讀讀 GPT 的槽狀態，存到 slots.txt（App 的報告會讀），並把中文摘要印出來給失敗訊息用
read_slots() {
  python3 "$CHECK" slots "$CUR_SLOT" > "$SLOTS.tmp" 2>&1; mv -f "$SLOTS.tmp" "$SLOTS"
  cat "$SLOTS" >> "$LOG"
  sed -n 's/^SUMMARY //p' "$SLOTS" | head -1
}
CUR_SLOT=""
cleanup() { c4i_resume_openpilot >> "$LOG" 2>&1; rm -rf "${C4I_RUNTIME_UNIT_DIR:-/run/systemd/system}/c4i-agnos.service.d" 2>/dev/null; }
trap cleanup EXIT
c4i_set_proxy "$USE_PROXY" "$PROXY_PORT"
as_comma() { as_user "$@"; }

state AGNOS_PREPARE
[ -d "$STAGE" ] || fail "找不到 $STAGE"
[ -f "$CHECK" ] || fail "找不到 $CHECK"

# 1. 從 fork 自己的 launch_chffrplus.sh 找出它用的 agnos.py 與 manifest（各版本路徑不同）
why=$(c4i_find_agnos "$STAGE") || fail "$why"
c4i_find_agnos "$STAGE" >/dev/null

# 2. 版本比對（與開機腳本相同：字串完全比對）
TARGET_VER=$(c4i_target_agnos "$STAGE")
CUR_VER=$(cat "$C4I_VERSION_FILE")
echo "[$(date -u +%FT%TZ)] current=$CUR_VER target=$TARGET_VER mode=$MODE py=$AGNOS_PY manifest=$MANIFEST" >> "$LOG"
[ -n "$TARGET_VER" ] || fail "讀不到 fork 的 AGNOS_VERSION"
if [ "$MODE" = auto ] && [ "$CUR_VER" = "$TARGET_VER" ]; then state AGNOS_SKIP "$CUR_VER"; exit 0; fi

# 2b. v0.5：算出這台實際會刷的 manifest（靜態分析，不執行 fork 的程式碼）
MODEL=$(c4i_model)
EFF=$C4I/agnos.effective.json
rm -f "$EFF"
ov=$(python3 -I "$CHECK" effective "$AGNOS_PY" "$MANIFEST" "$MODEL" "$STAGE" "$EFF" 2>&1); ovc=$?
echo "$ov" >> "$LOG"
KIND=UNKNOWN; PATTERN=0; STRICT=0
case $ovc in
  0) [ -f "$EFF" ] || fail "算不出實際會刷的 manifest（見 agnos.log）"
     chmod 644 "$EFF"; FLASH_MANIFEST=$EFF
     KIND=$(printf '%s\n' "$ov" | sed -n 's/^KIND //p' | head -1)
     printf '%s\n' "$ov" | grep -q '^PATTERN ' && PATTERN=1
     printf '%s\n' "$ov" | grep -qx 'STRICT 1' && STRICT=1
     log "實際會刷的 manifest：$KIND（$(printf '%s\n' "$ov" | sed -n 's/^NOTE //p' | head -1)）" ;;
  5) FLASH_MANIFEST=$MANIFEST ;;
  *) fail "無法判斷這個 fork 實際會刷的內容（見 agnos.log），沒有寫任何分割區" ;;
esac

# 降版（v0.3）：預設拒絕。只有同時符合下面四項才放行（App 也會先擋，這裡是第二道）：
#   ALLOW_DOWNGRADE=1、CONFIRM_TEXT 等於「降版 <目標版本>」（使用者在 App 按的確認按鈕上的字；v0.5 以前是打字）、
#   fork 的 agnos.py 不改 manifest 或是認得的寫法（v0.4/v0.5）、
#   devcheck.state 是「SUPPORTED <目標版本> <實際 manifest 的 sha256>」（實際會刷的 boot 映像有這台的裝置樹）
if agnos_is_downgrade "$TARGET_VER" "$CUR_VER"; then
  [ "${ALLOW_DOWNGRADE:-0}" = 1 ] || fail "拒絕降版：fork 要 AGNOS $TARGET_VER，這台目前是 $CUR_VER"
  [ "${CONFIRM_TEXT:-}" = "降版 $TARGET_VER" ] || fail "拒絕降版：沒有正確的降版確認"
  # v0.4：用不認得的方式改 manifest 的 agnos.py → 算不出實際會刷什麼 → 一律拒絕
  [ "$KIND" != UNKNOWN ] || fail "拒絕降版：這個 fork 的 agnos.py 刷寫時會改掉 manifest（$(printf '%s\n' "$ov" | sed -n 's/^REWRITES //p' | head -1)）"
  read -r d_res d_ver d_sha _ < "$C4I/devcheck.state" 2>/dev/null || d_res=""
  [ "$d_res" = SUPPORTED ] && [ "$d_ver" = "$TARGET_VER" ] && [ "$d_sha" = "$(sha256sum "$FLASH_MANIFEST" | cut -d' ' -f1)" ] \
    || fail "拒絕降版：沒有通過「目標 AGNOS 支援這台裝置」的檢查（${d_res:-沒有檢查結果}）"
  echo "[$(date -u +%FT%TZ)] 進階降版：$CUR_VER → $TARGET_VER（已按鈕確認、devcheck SUPPORTED、實際 manifest：$KIND）" >> "$LOG"
elif [ "$KIND" = UNKNOWN ]; then
  log "注意：這個 fork 的 agnos.py 刷寫時會用不認得的方式改 manifest（見上面 REWRITES 行），照原本的 manifest 刷"
fi

# 2c. v0.5：fork 的 agnos.py 刷寫時讀的是「目前的」/data/openpilot 裡那份隱藏清單（不是暫存裡的）。
#     用同樣的規則對「目前的 /data/openpilot」再算一次：結果必須和上面那份完全一樣，否則刷進去的會是別的內容。
FLASH_CMD=(python3 "$AGNOS_PY" "$FLASH_MANIFEST")
if [ "$STRICT" = 1 ]; then
  FLASH_CMD=(python3 "$CHECK" flash "$AGNOS_PY" "$FLASH_MANIFEST")
  log "照算好的實際 manifest 刷，不受目前的 /data/openpilot 影響"
elif [ "$PATTERN" = 1 ]; then
  # v0.6：這一次的輸入已經是上面算好的實際 manifest，所以 log 裡的 KIND PLAIN（找不到檔案）代表「不會再換」，是正常結果
  echo "[$(date -u +%FT%TZ)] 複查：用目前的 /data/openpilot 再算一次（輸入是上面那份實際 manifest；下面的 KIND PLAIN 代表不會再被換掉，屬正常）" >> "$LOG"
  python3 -I "$CHECK" effective "$AGNOS_PY" "$EFF" "$MODEL" "$C4I_DATA/openpilot" "$EFF.live" >> "$LOG" 2>&1 \
    || fail "無法確認目前的 /data/openpilot 會不會改變刷寫內容，沒有寫任何分割區"
  if ! cmp -s "$EFF" "$EFF.live"; then
    rm -f "$EFF.live"
    fail "目前的 /data/openpilot 裡有另一份 $(printf '%s\n' "$ov" | sed -n 's/^HIDDEN //p' | head -1)，fork 的 agnos.py 刷寫時會改用它，和檢查過的不一樣；沒有寫任何分割區"
  fi
  rm -f "$EFF.live"
  hid=$(printf '%s\n' "$ov" | sed -n 's/^HIDDEN //p' | head -1)
  if [ -n "$hid" ] && [ -f "$C4I_DATA/openpilot${hid#/data/openpilot}" ]; then
    log "複查通過：目前的 /data/openpilot 有 ${hid##*/}，內容和檢查過的一樣，刷寫內容不變"
  else
    log "複查通過：目前的 /data/openpilot 沒有 ${hid##*/}，fork 不會再換任何分割區，刷寫內容不變"
  fi
fi

# 3. 安全檢查（全部唯讀）
as_user_in "$STAGE" python3 "$CHECK" check "$FLASH_MANIFEST" >> "$LOG" 2>&1 || fail "manifest 不符合安全規則（見 agnos.log）"
as_comma python3 -c "import requests, lzma" >> "$LOG" 2>&1 || fail "這台的 python 缺 requests 或 lzma"
as_user_in "$STAGE" python3 "$AGNOS_PY" --help > /dev/null 2>> "$LOG" || fail "這個 fork 的 agnos.py 載入失敗（見 agnos.log）"
[ "$(cat $C4I_PARAMS/IsOnroad 2>/dev/null)" = 1 ] && fail "裝置在 onroad 狀態"
CUR_SLOT=$(${C4I_ABCTL:-abctl} --boot_slot 2>>"$LOG" | tr -d '[:space:]')
case "$CUR_SLOT" in _a|_b) log "目前的槽 $CUR_SLOT";; *) fail "abctl 讀不到目前的槽";; esac
log "刷寫前槽狀態：$(read_slots)"

# 3b. v0.4 記憶體：AGNOS 給每個背景服務 128M，agnos.py 刷 system 會被砍（v0.3 實測）。
#     c4i_launch.sh 已把這個工作放到 c4i.slice 並放寬上限；這裡確認真的生效，不夠就在寫任何東西之前停下。
lim=$(c4i_wait_mem_limit "$NEED_MEM_MB") \
  || fail "這個工作的記憶體上限只有 ${lim} MB（需要至少 ${NEED_MEM_MB} MB），沒有寫任何分割區"
log "記憶體上限 ${lim} MB；系統可用 $(c4i_mem_avail_mb) MB"
if [ "$PAUSE_OPENPILOT" = 1 ]; then
  c4i_pause_openpilot >> "$LOG" 2>&1 || fail "無法暫停 openpilot（comma.service）"
  log "已暫停 openpilot（結束時會自動重新啟動）"
  sleep 3
fi
avail=$(c4i_mem_avail_mb)
[ -n "$avail" ] && [ "$avail" -lt 700 ] \
  && fail "$( [ "$PAUSE_OPENPILOT" = 1 ] && printf '已暫停 openpilot，' )裝置可用記憶體仍只有 ${avail} MB（建議至少 700 MB），沒有寫任何分割區；可以重開機後再試"

# 4. 刷到另一個槽（agnos.py 不帶參數 = 只刷不切）；已刷好的分割區會自動跳過，所以可以重跑
for try in 1 2 3; do
  state AGNOS_FLASH "try=$try"
  if as_user_in "$STAGE" "${FLASH_CMD[@]}" >> "$LOG" 2>&1; then break; fi
  if [ "$try" = 3 ]; then
    sl=$(read_slots)
    fail "刷寫失敗 3 次，目前的槽 $CUR_SLOT 沒動。槽狀態：${sl:-讀不到}"
  fi
  sleep 15
done

# 5. 獨立驗證另一個槽（唯讀）
state AGNOS_VERIFY
as_user_in "$STAGE" python3 "$CHECK" verify "$AGNOS_PY" "$FLASH_MANIFEST" >> "$LOG" 2>&1 || fail "刷完驗證不通過。槽狀態：$(read_slots)"
log "刷寫後槽狀態：$(read_slots)"
state AGNOS_READY "$TARGET_VER"
