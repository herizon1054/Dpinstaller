#!/usr/bin/env bash
# c4i_launch.sh v1（v0.4 新增）— 用 systemd-run 啟動安裝器的重工作，並放寬「只給這個工作」的記憶體上限。
# 用法（App 用 adb shell 以 root 執行）：
#   c4i_launch.sh UNIT MEMMAX [-p 屬性=值]... -- /bin/bash 腳本 參數...
#   例：c4i_launch.sh c4i-agnos 1536M -p Nice=10 -- /bin/bash /data/c4i/c4i_agnos_flash.sh /data/c4i/agnos.env
#
# 為什麼需要（v0.3 實測，C4 dmesg：Memory cgroup out of memory: Kill process (python3) anon-rss 122 MB）：
#   AGNOS 給「每一個」背景服務設 MemoryMax=128M（/usr/lib/systemd/system/service.d/background.conf），
#   systemd-run 開的暫時服務也一樣；system.slice 整體另外是 512M。agnos.py 刷 system 分割區時，
#   一次會把一整塊 sparse 資料讀進記憶體，超過 128M 就被砍。
# 這裡做的事（都只影響這個 UNIT，而且只在記憶體裡的 /run，重開機就消失）：
#   1. /run/systemd/system/UNIT.service.d/background.conf → /dev/null
#      （AGNOS 自己的 app 服務也是用同名的 background.conf 蓋掉那個 128M；system.slice 和 service.d 的設定一個字都不改）
#   2. 放到自己的 c4i.slice（不在 system.slice 下面，不受 512M 限制），並設 MemoryMax=MEMMAX，仍然有上限
#   3. 啟動後再用 systemctl set-property --runtime 對這個 UNIT 設一次 MemoryMax（萬一第 1 步沒被讀到）
# 工作腳本自己啟動時會再檢查一次實際上限（c4i_wait_mem_limit），不夠就在寫任何東西之前停下。
set -u
UNIT="${1:?unit}"; MEM="${2:?memmax}"; shift 2
case "$UNIT" in c4i-*) ;; *) echo "只接受 c4i- 開頭的服務名稱"; exit 2;; esac
case "$MEM" in [0-9]*[MG]) ;; *) echo "MEMMAX 格式不對：$MEM"; exit 2;; esac
PROPS=()
while [ $# -gt 0 ] && [ "$1" != "--" ]; do
  case "$1" in -p) PROPS+=(-p "$2"); shift 2;; *) echo "不認得的參數：$1"; exit 2;; esac
done
[ "${1:-}" = "--" ] && shift
[ $# -gt 0 ] || { echo "缺少要執行的指令"; exit 2; }

RUNDIR="${C4I_RUNTIME_UNIT_DIR:-/run/systemd/system}/$UNIT.service.d"
mkdir -p "$RUNDIR" && ln -sfn /dev/null "$RUNDIR/background.conf" \
  || echo "警告：無法建立 $RUNDIR/background.conf（工作腳本會再檢查實際的記憶體上限）"

systemctl reset-failed "$UNIT" 2>/dev/null
systemd-run --unit="$UNIT" --collect --slice=c4i.slice -p MemoryMax="$MEM" "${PROPS[@]}" "$@" || exit $?
systemctl set-property --runtime "$UNIT.service" MemoryMax="$MEM" 2>/dev/null \
  || echo "警告：set-property 沒有成功（工作腳本會再檢查實際的記憶體上限）"
exit 0
