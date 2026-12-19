#!/usr/bin/env bash
# 在 Linux 電腦上跑：建立假 C4 → 啟動 fake_c4.py → 用 App 本身的程式碼跑完整流程。需要 root（建立 comma 使用者）。
# 用法：run_verify.sh APP_CLASSES_DIR VERIFY_CLASSES_DIR ANDROID_ALL_JAR KOTLIN_STDLIB_JAR
# v0.6：整套跑兩次——第一次是 AGNOS 20.8 的 adbd（maxdata 256 KB），第二次模擬 AGNOS 18.4 的舊 adbd
#       （版本 0x01000000、maxdata 4096、會檢查 checksum）：任何一個超過 4096 bytes 的封包都會讓假 C4 直接判失敗。
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); PROJ=$(cd "$HERE/../.." && pwd)
# v0.5：先跑 effective 的單元測試（和 dplcc 同寫法的 restore_partitions 實際執行比對、寫法變形一律不認得）
python3 -I "$HERE/test_effective.py" "$PROJ/app/src/main/assets/c4i/c4i_agnos_check.py"
run_one() {  # $1=名稱 $2=PORT $3=ROOT，其餘是給 fake_c4.py 的環境變數
  local name=$1 port=$2 root=$3; shift 3
  echo; echo "======== $name ========"
  bash "$HERE/setup_fake_root.sh" "$root" >/tmp/c4fake-setup-$port.log
  env "$@" python3 "$HERE/fake_c4.py" "$port" "$root" >/tmp/c4fake-adbd-$port.log 2>&1 & local fpid=$!
  sleep 1
  local rc=0
  java -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp "$VCP" VerifyInstallerKt "$port" "$root" "$PROJ/app/src/main/assets" all || rc=$?
  kill $fpid 2>/dev/null; wait $fpid 2>/dev/null || true
  if grep -q '協定檢查失敗' /tmp/c4fake-adbd-$port.log; then grep '協定檢查失敗' /tmp/c4fake-adbd-$port.log; rc=3; fi
  [ $rc = 0 ] || { echo "!! $name 失敗（rc=$rc）"; exit $rc; }
}
VCP="$2:$1:$4:$3"
run_one "AGNOS 20.8 的 adbd（maxdata 256 KB）" 5137 /tmp/c4fake
run_one "AGNOS 18.4 的舊 adbd（maxdata 4096、檢查 checksum）" 5138 /tmp/c4fake2 FAKE_MAXDATA=4096 FAKE_VERSION=0x01000000
echo; echo "兩種 adbd 都全部通過"
