# c4i preflight v3（v0.6：boot_id；v0.15：每份備份的 fork / 分支 / commit） — 安裝前檢查（設計文件 v0.2 第 9.1 節）。全部唯讀，不寫任何檔案。
# App 直接當作 shell 指令送出（不推送到 C4），輸出 key=value，多行內容用 base64。
D="${C4I_DATA:-/data}"; C="$D/c4i"
b64() { base64 2>/dev/null | tr -d '\n'; }
echo "model=$(tr -d '\0' < /sys/firmware/devicetree/base/model 2>/dev/null)"
echo "agnos=$(cat /VERSION 2>/dev/null)"
echo "uid=$(id -u)"
echo "data_avail_kb=$(df -Pk "$D" 2>/dev/null | awk 'NR==2{print $4}')"
echo "is_onroad=$(cat $D/params/d/IsOnroad 2>/dev/null)"
echo "is_offroad=$(cat $D/params/d/IsOffroad 2>/dev/null)"
echo "adb_enabled=$(cat $D/params/d/AdbEnabled 2>/dev/null)"
if [ -d "$D/openpilot/.git" ] || [ -f "$D/openpilot/.git" ]; then
  echo "op_git=1"
  echo "op_remote=$(git -c safe.directory=* -C $D/openpilot config --get remote.origin.url 2>/dev/null)"
  echo "op_branch=$(git -c safe.directory=* -C $D/openpilot rev-parse --abbrev-ref HEAD 2>/dev/null)"
  echo "op_sha=$(git -c safe.directory=* -C $D/openpilot rev-parse HEAD 2>/dev/null)"
  echo "op_date=$(git -c safe.directory=* -C $D/openpilot log -1 --format=%cI 2>/dev/null)"
  echo "op_dirty=$(git --no-optional-locks -c safe.directory=* -C $D/openpilot status --porcelain 2>/dev/null | head -50 | wc -l)"
elif [ -e "$D/openpilot" ]; then echo "op_git=0"; else echo "op_git=none"; fi
echo "op_agnos=$(sed -n 's/.*AGNOS_VERSION="\([^"]*\)".*/\1/p' $D/openpilot/launch_env.sh 2>/dev/null | head -1)"
echo "continue_b64=$(cat $D/continue.sh 2>/dev/null | head -c 4000 | b64)"
echo "c4_epoch=$(date -u +%s)"
echo "net=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 6 https://github.com 2>/dev/null)"
P=/usr/local/venv/bin:$PATH
for t in git git-lfs xz curl systemd-run runuser python3 abctl base64; do
  echo "tool_$t=$(PATH=$P command -v $t 2>/dev/null)"
done
echo "unit_install=$(systemctl is-active c4i-install 2>/dev/null)"
echo "unit_agnos=$(systemctl is-active c4i-agnos 2>/dev/null)"
echo "unit_switch=$(systemctl is-active c4i-switch 2>/dev/null)"
echo "unit_adbwatch=$(systemctl is-active c4i-adbwatch 2>/dev/null)"
echo "adbwatch_boot=$(grep -c c4i-adbwatch $D/continue.sh 2>/dev/null)"
echo "adbwatch_script=$([ -x $C/helper/adbwatch.sh ] && echo 1 || echo 0)"
echo "param_watcher=$(systemctl list-unit-files adb-param-watcher.service 2>/dev/null | grep -c adb-param-watcher)"
echo "state=$(cat $C/state 2>/dev/null)"
echo "state_bootid=$(cat $C/state.bootid 2>/dev/null)"
echo "boot_id=$(cat ${C4I_BOOTID_FILE:-/proc/sys/kernel/random/boot_id} 2>/dev/null)"
echo "agnos_state=$(cat $C/agnos.state 2>/dev/null)"
echo "stage_info_b64=$(cat $C/stage.info 2>/dev/null | b64)"
echo "safe_staging=$(mountpoint -q $D/safe_staging/merged 2>/dev/null && echo mounted)"
echo "boot_slot=$(abctl --boot_slot 2>/dev/null)"
echo "backups_b64=$(ls -1 $C/backup 2>/dev/null | grep -v '\.continue\.sh$' | b64)"
# v0.15：每份備份的 git 資訊（直接讀備份目錄；沒有 .git 就留空）。欄位用 tab 分開：名稱 remote 分支 commit 日期 AGNOS
c4i_backup_info() { local d g; for d in $C/backup/openpilot-*; do [ -d "$d" ] || continue
  if [ -e "$d/.git" ]; then g="git -c safe.directory=* -C $d"
    printf '%s\t%s\t%s\t%s\t%s\t%s\n' "${d##*/}" "$($g config --get remote.origin.url 2>/dev/null)" "$($g rev-parse --abbrev-ref HEAD 2>/dev/null)" \
      "$($g log -1 --format=%h 2>/dev/null)" "$($g log -1 --format=%cI 2>/dev/null)" "$(sed -n 's/.*AGNOS_VERSION="\([^"]*\)".*/\1/p' "$d/launch_env.sh" 2>/dev/null | head -1)"
  else printf '%s\t\t\t\t\t\n' "${d##*/}"; fi
done; }
echo "backup_info_b64=$(c4i_backup_info 2>/dev/null | b64)"
echo "manager=$(pgrep -f 'manager.py' 2>/dev/null | head -1)"
echo "end=1"
