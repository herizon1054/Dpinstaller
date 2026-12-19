#!/usr/bin/env bash
# c4i_agnos_devcheck.sh v3（v0.3 新增；v0.4 加上 agnos.py 改寫 manifest 的檢查 → BLOCKED；
#   v0.5：認得 dplcc 那種「依機型從 agnos_tici.json 換 abl/boot」時，改檢查這台「實際會刷」的 manifest）
# — 唯讀檢查：已下載的 fork 要的 AGNOS 是否支援這台 C4。
# 只給「進階降版」用。由手機 App 推送到 /data/c4i/，用 c4i_launch.sh 執行：
#   /data/c4i/c4i_launch.sh c4i-devcheck 512M -p Nice=10 -- /bin/bash /data/c4i/c4i_agnos_devcheck.sh /data/c4i/devcheck.env
# 做法（詳見 c4i_agnos_check.py 的 devcheck）：
#   1. 對照組：讀目前開機槽的 boot 分割區（唯讀），必須找得到這台的型號字串（comma mici）。
#   2. 下載 fork manifest 裡的 boot 映像（不存檔，邊解壓邊找），核對雜湊，再找同一個型號字串。
# 結果寫到 /data/c4i/devcheck.state：
#   SUPPORTED <目標版本> <實際 manifest 的 sha256> [OVERRIDE] / UNSUPPORTED … / UNKNOWN <原因> / ERROR <原因>
#     （v0.5：sha256 是 /data/c4i/agnos.effective.json 的；OVERRIDE = abl/boot 換成 fork 的 agnos_tici.json 版本，
#       boot 有檢查到，abl 沒辦法檢查）
#   BLOCKED <原因>（v0.4）：fork 的 agnos.py 用「不認得的方式」改 manifest，算不出實際會刷什麼
# 這支腳本不寫任何分割區、不切槽、不重開機。
set -u
ENV_FILE="${1:-/data/c4i/agnos.env}"
# shellcheck disable=SC1090
[ -f "$ENV_FILE" ] && source "$ENV_FILE"
: "${USE_PROXY:=0}" "${PROXY_PORT:=18080}"
HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
source "$HERE/common.sh"
STAGE="${STAGE:-$C4I/stage/openpilot}"
LOG=$C4I/agnos.log
STATE=$C4I/devcheck.state
CHECK=$C4I/c4i_agnos_check.py
cleanup() { rm -rf "${C4I_RUNTIME_UNIT_DIR:-/run/systemd/system}/c4i-devcheck.service.d" 2>/dev/null; }
trap cleanup EXIT
dstate() { write_state "$STATE" "$*"; echo "[$(date -u +%FT%TZ)] DEVCHECK $*" >> "$LOG"; }
c4i_set_proxy "$USE_PROXY" "$PROXY_PORT"

dstate RUNNING
[ -d "$STAGE" ] || { dstate ERROR "找不到 $STAGE"; exit 1; }
why=$(c4i_find_agnos "$STAGE") || { dstate ERROR "$why"; exit 1; }
c4i_find_agnos "$STAGE" >/dev/null
TARGET_VER=$(c4i_target_agnos "$STAGE")
[ -n "$TARGET_VER" ] || { dstate ERROR "讀不到 fork 的 AGNOS_VERSION"; exit 1; }
MODEL=$(c4i_model)
[ -n "$MODEL" ] || { dstate UNKNOWN "讀不到這台的裝置型號"; exit 1; }
# v0.5：照 fork 自己的規則算出「這台實際會刷」的 manifest（dplcc：mici/tici 換 abl/boot，tizi 不換）。
#       只做靜態分析，不執行 fork 的程式碼；只寫 $EFF。
EFF=$C4I/agnos.effective.json
rm -f "$EFF"
ov=$(python3 -I "$CHECK" effective "$AGNOS_PY" "$MANIFEST" "$MODEL" "$STAGE" "$EFF" 2>&1); ovc=$?
echo "$ov" >> "$LOG"
if [ $ovc = 5 ]; then
  dstate BLOCKED "這個 fork 的 agnos.py 刷寫時會改掉 manifest：$(printf '%s\n' "$ov" | sed -n 's/^REWRITES //p' | head -1)；不是安裝器認得的寫法（$(printf '%s\n' "$ov" | sed -n 's/^UNKNOWN //p' | head -1)）"
  exit 0
elif [ $ovc != 0 ] || [ ! -f "$EFF" ]; then
  dstate ERROR "無法算出這台實際會刷的 manifest（見 agnos.log）"; exit 1
fi
chmod 644 "$EFF"
KIND=$(printf '%s\n' "$ov" | sed -n 's/^KIND //p' | head -1)
python3 -I "$CHECK" check "$EFF" >> "$LOG" 2>&1 || { dstate ERROR "實際會刷的 manifest 不符合安全規則（見 agnos.log）"; exit 1; }
MSHA=$(sha256sum "$EFF" | cut -d' ' -f1)
TAG=""; [ "$KIND" = OVERRIDE ] && TAG=OVERRIDE
SLOT=$(${C4I_ABCTL:-abctl} --boot_slot 2>/dev/null | tr -d '[:space:]')
case "$SLOT" in _a|_b) ;; *) dstate UNKNOWN "abctl 讀不到目前的槽（$SLOT）"; exit 1;; esac
CTRL="${C4I_BOOTDEV_DIR:-/dev/disk/by-partlabel}/boot$SLOT"
echo "[$(date -u +%FT%TZ)] devcheck target=$TARGET_VER model=$MODEL slot=$SLOT control=$CTRL manifest=$MANIFEST kind=$KIND effective=$EFF" >> "$LOG"

# 以 root 執行（讀 boot 分割區需要權限）；只讀
env "${PROXY_ENV[@]}" python3 -I "$CHECK" devcheck "$EFF" "$MODEL" "$CTRL" > "$C4I/devcheck.out" 2>&1
rc=$?
cat "$C4I/devcheck.out" >> "$LOG"
case $rc in
  0) dstate SUPPORTED "$TARGET_VER" "$MSHA" $TAG ;;
  4) dstate UNSUPPORTED "$TARGET_VER" "$MSHA" $TAG ;;
  3) dstate UNKNOWN "對照組失敗：目前的槽也找不到 $MODEL，無法判斷" ;;
  *) dstate ERROR "下載或雜湊錯誤（見 agnos.log）" ;;
esac
exit 0
