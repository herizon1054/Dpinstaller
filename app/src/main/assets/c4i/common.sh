# c4i common.sh v2（v0.4：記憶體上限檢查、暫停 openpilot） — 安裝器各腳本共用的設定與小函式（由手機 App 推送到 /data/c4i/）。
# 所有路徑都可以用環境變數覆寫，只是為了在電腦上用假目錄測試；在 C4 上一律用預設值。
C4I_DATA="${C4I_DATA:-/data}"
C4I="${C4I_ROOT:-$C4I_DATA/c4i}"
C4I_PARAMS="${C4I_PARAMS:-$C4I_DATA/params/d}"
C4I_VERSION_FILE="${C4I_VERSION_FILE:-/VERSION}"
# 以哪個使用者身分跑 git / agnos.py（C4 上是 comma；測試時設成空字串 = 用目前的使用者）
C4I_RUN_AS="${C4I_RUN_AS-comma}"
C4I_RUN_HOME="${C4I_RUN_HOME:-/home/comma}"

# 不 source /etc/profile：腳本用 set -u，/etc/profile 裡未定義的變數（例如 PS1）會讓腳本直接結束。
# Merlin 的 C4：git-lfs、python 在 venv（systemd-run 的預設 PATH 沒有）
export PATH="/usr/local/venv/bin:$PATH:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

PROXY_ENV=()
c4i_set_proxy() {  # $1=USE_PROXY $2=PROXY_PORT
  PROXY_ENV=()
  if [ "${1:-0}" = 1 ]; then
    local p="http://127.0.0.1:${2:-18080}"
    PROXY_ENV=("https_proxy=$p" "HTTPS_PROXY=$p" "http_proxy=$p" "HTTP_PROXY=$p" "no_proxy=localhost,127.0.0.1")
  fi
}

# 以 comma 身分（或測試時的目前使用者）執行，帶上 PATH 與代理設定
as_user() {
  if [ -n "$C4I_RUN_AS" ] && [ "$(id -un)" != "$C4I_RUN_AS" ]; then
    runuser -u "$C4I_RUN_AS" -- env HOME="$C4I_RUN_HOME" PATH="$PATH" "${PROXY_ENV[@]}" "$@"
  else
    env PATH="$PATH" "${PROXY_ENV[@]}" "$@"
  fi
}

# 在 openpilot 目錄裡、以 PYTHONPATH=該目錄 執行（和 launch_openpilot.sh 一樣），
# 新版 agnos.py 會 import openpilot.system.updated.casync…，沒有 PYTHONPATH 會直接 ImportError。
# $1=openpilot 目錄 其餘=指令
as_user_in() {
  local d="$1"; shift
  as_user env PYTHONPATH="$d" sh -c 'cd "$0" && exec "$@"' "$d" "$@"
}

# AGNOS 版本比對：前兩段數字（20.8-sunnypilot.1 → 20.8）。$1 < $2 時回傳 0（是降版）。
agnos_is_downgrade() {  # $1=目標 $2=目前
  local t c
  t=$(printf '%s' "$1" | sed -n 's/^\([0-9]\{1,\}\)\(\.\([0-9]\{1,\}\)\)\{0,1\}.*/\1 \3/p')
  c=$(printf '%s' "$2" | sed -n 's/^\([0-9]\{1,\}\)\(\.\([0-9]\{1,\}\)\)\{0,1\}.*/\1 \3/p')
  [ -n "$t" ] && [ -n "$c" ] || return 1
  set -- $t $c
  [ "${1}" -lt "${3}" ] && return 0
  [ "${1}" -eq "${3}" ] && [ "${2:-0}" -lt "${4:-0}" ] && return 0
  return 1
}

# 從 openpilot 目錄的 launch_chffrplus.sh 找出它用的 agnos.py 與 manifest（各版本路徑不同）
# $1=openpilot 目錄；成功時設定 AGNOS_PY、MANIFEST（絕對路徑），失敗時印出原因並回傳 1
c4i_find_agnos() {
  local d="$1" lc="$1/launch_chffrplus.sh"
  [ -f "$lc" ] || { echo "fork 沒有 launch_chffrplus.sh"; return 1; }
  AGNOS_PY=$(sed -n 's/^[[:space:]]*AGNOS_PY="\$DIR\/\(.*\)"[[:space:]]*$/\1/p' "$lc" | head -1)
  MANIFEST=$(sed -n 's/^[[:space:]]*MANIFEST="\$DIR\/\(.*\)"[[:space:]]*$/\1/p' "$lc" | head -1)
  [ -n "$AGNOS_PY" ] || AGNOS_PY=openpilot/common/hardware/comma/agnos.py
  [ -n "$MANIFEST" ] || MANIFEST=openpilot/system/hardware/comma/agnos.json
  AGNOS_PY="$d/$AGNOS_PY"; MANIFEST=$(readlink -f "$d/$MANIFEST")
  [ -f "$AGNOS_PY" ] || { echo "找不到 $AGNOS_PY"; return 1; }
  [ -f "$MANIFEST" ] || { echo "找不到 manifest"; return 1; }
  case "$MANIFEST" in "$(readlink -f "$d")"/*) ;; *) echo "manifest 指到 fork 目錄外面：$MANIFEST"; return 1;; esac
  return 0
}

# fork 要的 AGNOS 版本（launch_env.sh 的 AGNOS_VERSION）
c4i_target_agnos() { sed -n 's/.*AGNOS_VERSION="\([^"]*\)".*/\1/p' "$1/launch_env.sh" 2>/dev/null | head -1; }

# 這台 C4 的裝置樹型號（comma 4 是「comma mici」）
c4i_model() { tr -d '\000' < "${C4I_MODEL_FILE:-/sys/firmware/devicetree/base/model}" 2>/dev/null; }

# 原子寫入一行狀態：$1=狀態檔 其餘=內容
write_state() { local f="$1"; shift; printf '%s\n' "$*" > "$f.tmp" && mv -f "$f.tmp" "$f"; }

ts_utc() { date -u +%Y%m%dT%H%M%SZ; }
# v0.14：印出第一個還在跑的安裝器工作（沒有就回傳 1）。2026-12-15 實測：刷 AGNOS 途中還原＋重開機把刷寫中斷。
c4i_busy_unit() { local u; for u in "$@"; do case "$(${C4I_SYSTEMCTL:-systemctl} is-active "$u" 2>/dev/null)" in active|activating) echo "$u"; return 0;; esac; done; return 1; }

# v0.6：這次開機的 boot_id（每次開機都不同）。切換或還原完成時記下來，App 之後比對就知道「重開機過了沒」，
# 不用看時鐘（C4 沒有 GPS/網路時開機後時鐘常常差好幾個月）。
c4i_boot_id() { cat "${C4I_BOOTID_FILE:-/proc/sys/kernel/random/boot_id}" 2>/dev/null; }

# ---- v0.4：記憶體上限 ----
# 這個程式實際受到的記憶體上限（MB）：從 /proc/self/cgroup 的 cgroup v2 路徑往上走，取所有 memory.max 的最小值。
# 沒有上限時印 max。C4 是 cgroup v2 管記憶體（/sys/fs/cgroup），CPU 另外用 v1，所以只看「0::」那一行。
c4i_mem_limit_mb() {
  local rel dir v min=""
  rel=$(sed -n 's/^0::\(.*\)$/\1/p' "${C4I_PROC_CGROUP:-/proc/self/cgroup}" 2>/dev/null | head -1)
  dir="${C4I_CGROUP_ROOT:-/sys/fs/cgroup}$rel"
  while :; do
    if [ -r "$dir/memory.max" ]; then
      v=$(cat "$dir/memory.max" 2>/dev/null)
      case "$v" in ''|max) ;; *[!0-9]*) ;; *) v=$((v / 1048576)); { [ -z "$min" ] || [ "$v" -lt "$min" ]; } && min=$v;; esac
    fi
    [ "$dir" = "${C4I_CGROUP_ROOT:-/sys/fs/cgroup}" ] && break
    [ -z "$rel" ] && break
    dir=$(dirname "$dir")
  done
  echo "${min:-max}"
}
# 系統可用記憶體（MB，/proc/meminfo 的 MemAvailable）
c4i_mem_avail_mb() { awk '/^MemAvailable:/{print int($2/1024)}' "${C4I_MEMINFO:-/proc/meminfo}" 2>/dev/null; }
# 等到這個程式的記憶體上限 ≥ $1 MB（c4i_launch.sh 的 set-property 可能晚一點才生效），最多等 C4I_MEM_WAIT 秒。
# 成功回傳 0；否則印出目前上限並回傳 1。
c4i_wait_mem_limit() {
  local need="$1" i lim
  for i in $(seq 0 "${C4I_MEM_WAIT:-15}"); do
    lim=$(c4i_mem_limit_mb)
    { [ "$lim" = max ] || [ "$lim" -ge "$need" ]; } && { echo "$lim"; return 0; }
    sleep 1
  done
  echo "$lim"; return 1
}

# ---- v0.4：刷寫期間暫停 openpilot（comma.service，AGNOS 的 app.slice）----
# v0.10 起每次刷 AGNOS 都會用到（不再是選項）。c4i_pause_openpilot 停掉並設好「結束時一定重新啟動」。
C4I_OP_PAUSED=0
c4i_resume_openpilot() {
  [ "$C4I_OP_PAUSED" = 1 ] || return 0
  ${C4I_SYSTEMCTL:-systemctl} start comma && echo "[$(date -u +%FT%TZ)] 已重新啟動 openpilot（comma.service）"
  C4I_OP_PAUSED=0
}
c4i_pause_openpilot() {
  ${C4I_SYSTEMCTL:-systemctl} stop comma || return 1
  C4I_OP_PAUSED=1
  return 0
}
