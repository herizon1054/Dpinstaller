#!/usr/bin/env bash
# 建立假的 C4 根目錄（給 fake_c4.py 用）：/data、/VERSION、devicetree model、systemd-run/systemctl/abctl 替身、
# 兩個本機 git repo（模擬「目前安裝的版本」與「要安裝的 fork」），以及假的 agnos.py。
# 用法：setup_fake_root.sh ROOT   （需要 root：會建立 comma 使用者）
set -euo pipefail
ROOT=$1
rm -rf "$ROOT"; mkdir -p "$ROOT"/{data/params/d,shim,shimstate,repos,dev/by-partlabel,imgs,cg,gpt,run/systemd/system}
chmod 755 "$ROOT" "$ROOT/data"
id comma >/dev/null 2>&1 || useradd -m comma
echo "20.8-sunnypilot.1" > "$ROOT/VERSION"
printf 'comma mici\0' > "$ROOT/model"
# v0.3：目前開機槽（_a）的 boot 分割區替身：前後是雜訊，中間有 FDT 標頭和這台的型號字串（裝置檢查的對照組）
python3 - "$ROOT/dev/by-partlabel/boot_a" <<'P'
import os, sys
open(sys.argv[1], "wb").write(os.urandom(3 * 1024 * 1024 + 17) + b"\xd0\x0d\xfe\xed" + os.urandom(200) + b"comma mici\0" + os.urandom(1024 * 1024))
P
# v0.4：假的 /proc/meminfo、cgroup 樹、GPT（boot_a 使用中且正常；boot_b 可開機）
printf 'MemTotal:        3702784 kB\nMemAvailable:    2372608 kB\n' > "$ROOT/meminfo"
python3 - "$ROOT/gpt/sde" <<'P'
import struct, sys
SS = 4096
def attr(pri, act, ret, suc, unb): return (pri << 48) | (act << 50) | (ret << 51) | (suc << 54) | (unb << 55)
img = bytearray(SS * 4)
hdr = bytearray(SS); hdr[:8] = b"EFI PART"; struct.pack_into("<QII", hdr, 72, 2, 4, 128)
img[SS:2 * SS] = hdr
for i, (n, a) in enumerate([("xbl_a", 0), ("boot_a", attr(3, 1, 6, 1, 0)), ("boot_b", attr(1, 0, 7, 0, 0)), ("system_a", 0)]):
  e = bytearray(128); struct.pack_into("<Q", e, 48, a); nb = n.encode("utf-16le"); e[56:56 + len(nb)] = nb
  img[2 * SS + i * 128: 2 * SS + (i + 1) * 128] = e
open(sys.argv[1], "wb").write(img)
P
chmod 666 "$ROOT/gpt/sde"
# v0.6：清除舊槽用——開機參數、這次開機的 boot_id、boot_b（4 MB）、system_b 的 /VERSION（debugfs 替身讀 .VERSION 檔）
echo "console=ttyMSM0 androidboot.slot_suffix=_a androidboot.hardware=qcom" > "$ROOT/cmdline"
echo "11111111-2222-3333-4444-555555555555" > "$ROOT/boot_id"
head -c $((4 * 1024 * 1024)) /dev/urandom > "$ROOT/dev/by-partlabel/boot_b"
: > "$ROOT/dev/by-partlabel/system_b"; echo "18.4" > "$ROOT/dev/by-partlabel/system_b.VERSION"
: > "$ROOT/dev/by-partlabel/system_a"; echo "20.8-sunnypilot.1" > "$ROOT/dev/by-partlabel/system_a.VERSION"
# 測試用：直接改假 GPT 某個 boot 槽的屬性（name pri act ret suc unb）
cat > "$ROOT/gptset.py" <<'P'
import struct, sys
g, name, pri, act, ret, suc, unb = sys.argv[1], sys.argv[2], *map(int, sys.argv[3:8])
with open(g, "r+b") as f:
  for i in range(4):
    f.seek(2 * 4096 + i * 128); e = f.read(128)
    if e[56:128].decode("utf-16le", "ignore").split("\0")[0] == name:
      f.seek(2 * 4096 + i * 128 + 48); f.write(struct.pack("<Q", (pri << 48) | (act << 50) | (ret << 51) | (suc << 54) | (unb << 55)))
P
cat > "$ROOT/shim/debugfs" <<'S'
#!/usr/bin/env bash
# 替身：只支援 debugfs -c -R 'cat /VERSION' DEV（讀 DEV.VERSION）；有 $SHIM_STATE/debugfs_fail 就失敗
dev=${!#}
echo "debugfs $*" >> "$SHIM_STATE/debugfs.log"
[ -e "$SHIM_STATE/debugfs_fail" ] && { echo "debugfs: Bad magic number in super-block" >&2; exit 1; }
[ "$1 $2 $3" = "-c -R cat /VERSION" ] || { echo "unsupported" >&2; exit 2; }
cat "$dev.VERSION" 2>/dev/null || exit 1
S
echo 1 > "$ROOT/data/params/d/IsOffroad"; echo 0 > "$ROOT/data/params/d/IsOnroad"; echo 1 > "$ROOT/data/params/d/AdbEnabled"

cat > "$ROOT/shim/systemd-run" <<'S'
#!/usr/bin/env bash
unit=""; timer=0; slice=""; mem=""; all="$*"
while [ $# -gt 0 ]; do
  case "$1" in
    --unit=*) unit="${1#--unit=}";; --collect|--quiet) ;; -p|--property) case "$2" in MemoryMax=*) mem="${2#MemoryMax=}";; esac; shift;;
    --slice=*) slice="${1#--slice=}";;
    --on-active=*) timer=1;; -p*|--property=*) ;; *) break;;
  esac; shift
done
[ -n "$unit" ] || unit=run-$$
echo "$all" > "$SHIM_STATE/$unit.args"
# v0.4：模擬 AGNOS 的 cgroup：沒指定 slice → system.slice（512M），每個服務 128M（除非 /run 下有同名 background.conf 蓋掉、且有 MemoryMax）
R=$(dirname "$SHIM_STATE")
tobytes() { case "$1" in *G) echo $(( ${1%G} * 1073741824 ));; *M) echo $(( ${1%M} * 1048576 ));; *) echo "$1";; esac; }
if [ "$timer" = 0 ]; then
  sl=${slice:-system.slice}; d="$R/cg/$sl/$unit.service"; mkdir -p "$d"
  [ "$sl" = system.slice ] && echo 536870912 > "$R/cg/$sl/memory.max"
  if [ -L "$R/run/systemd/system/$unit.service.d/background.conf" ] && [ -n "$mem" ] && [ ! -f "$SHIM_STATE/ignore_mask" ]; then tobytes "$mem" > "$d/memory.max"
  else echo 134217728 > "$d/memory.max"; fi
  echo "0::/$sl/$unit.service" > "$R/proc_cgroup"
fi
if [ "$timer" = 1 ]; then echo "$*" > "$SHIM_STATE/$unit.timer"; echo "Running timer as unit: $unit.timer"; exit 0; fi
nohup "$@" > "$SHIM_STATE/$unit.out" 2>&1 < /dev/null &
echo $! > "$SHIM_STATE/$unit.pid"
echo "Running as unit: $unit.service"
S
cat > "$ROOT/shim/systemctl" <<'S'
#!/usr/bin/env bash
c=$1; shift
case "$c" in
  is-active) q=0; [ "${1:-}" = -q ] && { q=1; shift; }; rc=0
    for u in "$@"; do u=${u%.service}
      if [ -f "$SHIM_STATE/$u.pid" ] && kill -0 "$(cat "$SHIM_STATE/$u.pid")" 2>/dev/null && ! grep -q zombie /proc/$(cat "$SHIM_STATE/$u.pid")/status 2>/dev/null && [ "$(awk '/^State/{print $2}' /proc/$(cat "$SHIM_STATE/$u.pid")/status)" != Z ]; then
        [ $q = 1 ] || echo active
      else [ $q = 1 ] || echo inactive; rc=3; fi
    done; exit $rc;;
  stop) for u in "$@"; do [ "$u" = comma ] && echo stop >> "$SHIM_STATE/comma.log"
      if [ -f "$SHIM_STATE/$u.pid" ]; then p=$(cat "$SHIM_STATE/$u.pid"); kill "$p" 2>/dev/null
        # 和真的 systemctl stop 一樣：等服務真的停了才回來（最多 5 秒）
        for _ in $(seq 50); do kill -0 "$p" 2>/dev/null && [ "$(awk '/^State/{print $2}' /proc/$p/status 2>/dev/null)" != Z ] || break; sleep 0.1; done
      fi; done; exit 0;;
  start) for u in "$@"; do [ "$u" = comma ] && echo start >> "$SHIM_STATE/comma.log"; done; exit 0;;
  set-property) echo "$*" >> "$SHIM_STATE/set-property.log"; exit 0;;
  reboot) touch "$SHIM_STATE/rebooted"; exit 0;;
  *) exit 0;;
esac
S
# v0.18：date 假裝置時鐘（不改測試機的真時鐘）。shimstate/date_offset = 秒數偏移；-s 只記錄、套用到偏移
cat > "$ROOT/shim/date" <<'S'
#!/bin/bash
off=$(cat "$SHIM_STATE/date_offset" 2>/dev/null || echo 0)
for a in "$@"; do case "$a" in -s) set_mode=1;; esac; done
if [ -n "$set_mode" ]; then
  want=""; prev=""; for a in "$@"; do [ "$prev" = -s ] && want="$a"; prev="$a"; done
  echo "$*" >> "$SHIM_STATE/date_set.log"
  t=${want#@}; echo $(( t - $(/bin/date +%s) )) > "$SHIM_STATE/date_offset"; exit 0
fi
exec /bin/date -d "@$(( $(/bin/date +%s) + off ))" "$@"
S
cat > "$ROOT/shim/abctl" <<'S'
#!/usr/bin/env bash
echo "abctl $*" >> "$SHIM_STATE/abctl.log"
case "$1" in
  --boot_slot) cat "$SHIM_STATE/boot_slot" 2>/dev/null || echo _a;;
  --set_unbootable)
    # v0.6：和 agnos-builder 的 abctl 一樣：清掉 PRIORITY/ACTIVE/RETRIES/SUCCESS、設 UNBOOTABLE（只改那一個 boot 槽）
    [ -e "$SHIM_STATE/abctl_noop" ] && { echo "unknown option" >&2; exit 0; }
    case "$2" in 0) n=boot_a;; 1) n=boot_b;; *) exit 1;; esac
    python3 "$(dirname "$0")/../gptset.py" "$C4I_GPT_DEVS" "$n" 0 0 0 0 1;;
esac
S
chmod 755 "$ROOT"/shim/*

mkimg() {  # $1=輸出檔 $2=型號字串（none=沒有）；印出 hash_raw
  python3 - "$1" "$2" <<'P'
import hashlib, lzma, os, sys
model = sys.argv[2]
raw = os.urandom(5 * 1024 * 1024 + 3) + b"\xd0\x0d\xfe\xed" + os.urandom(100)
if model != "none": raw += model.encode() + b"\0"
raw += os.urandom(2 * 1024 * 1024)
open(sys.argv[1], "wb").write(lzma.compress(raw, preset=0))
print(hashlib.sha256(raw).hexdigest())
P
}
mkrepo() {  # $1=名稱 $2=AGNOS_VERSION $3=boot 映像裡的裝置樹型號（預設 comma mici；none=沒有）
            # $4=rewrite：agnos.py 用不認得的方式改 manifest；dplcc：照 dplcc 的 restore_partitions 寫法（v0.5）
            # $5=（dplcc 用）agnos_tici.json 那顆 boot 映像裡的型號
  local w="$ROOT/repos/$1-work"
  # v0.3：做一個假的 boot.img.xz（雜訊 + FDT 標頭 + 型號字串），hash_raw 是真的
  mkdir -p "$ROOT/imgs/$1"
  local hraw thraw=""
  hraw=$(mkimg "$ROOT/imgs/$1/boot.img.xz" "${3:-comma mici}")
  if [ "${4:-}" = dplcc ]; then mkdir -p "$ROOT/imgs/$1-tici"; thraw=$(mkimg "$ROOT/imgs/$1-tici/boot.img.xz" "${5:-comma mici}"); fi
  git init -q -b master "$w"
  ( cd "$w"
    git config user.email t@t; git config user.name t
    printf '#!/usr/bin/env bash\necho launching\n' > launch_openpilot.sh; chmod +x launch_openpilot.sh
    printf 'export AGNOS_VERSION="%s"\n' "$2" > launch_env.sh
    mkdir -p system/hardware/tici common/hardware/comma
    cat > launch_chffrplus.sh <<'L'
#!/usr/bin/env bash
DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" >/dev/null && pwd )"
function agnos_init {
  AGNOS_PY="$DIR/common/hardware/comma/agnos.py"
  MANIFEST="$DIR/system/hardware/tici/agnos.json"
}
L
    python3 - "$1" "$hraw" <<'P'
import json, sys
names = ["xbl", "xbl_config", "abl", "aop", "devcfg", "boot", "system"]
m = [{"name": n, "url": "https://example.invalid/%s.img.xz" % n, "hash": "a" * 64, "hash_raw": "b" * 64,
      "size": 4096, "sparse": n == "system", "full_check": n != "system", "has_ab": True} for n in names]
for p in m:
  if p["name"] == "boot":
    p["url"] = "https://example.invalid/%s/boot.img.xz" % sys.argv[1]; p["hash_raw"] = sys.argv[2]
json.dump(m, open("system/hardware/tici/agnos.json", "w"), indent=1)
P
    cat > common/hardware/comma/agnos.py <<'A'
#!/usr/bin/env python3
# 測試用的假 agnos.py：只寫標記檔，不碰任何分割區。
# 和真的 agnos.py 一樣 import openpilot.*（需要 PYTHONPATH=openpilot 目錄，v0.1 實測就是缺這個）
import json, os, sys
import openpilot.common.hardware.comma.c4fake_dep  # noqa: F401
D = os.environ["C4I_DATA"] + "/../dev"
def get_target_slot_number(): return 1
def verify_partition(slot, p): return os.path.exists(f"{D}/{p['name']}_{'ab'[slot]}.ok")
if __name__ == "__main__":
  if sys.argv[1] == "--help": print("usage"); sys.exit(0)
  verify = sys.argv[1] == "--verify"
  m = json.load(open(sys.argv[-1]))
  if verify:
    ok = all(verify_partition(1, p) for p in m)
    if ok: open(f"{D}/swapped", "w").write("b")
    sys.exit(0 if ok else 1)
  if os.path.exists(f"{D}/fail_flash"): print("Raw hash mismatch"); sys.exit(1)
  open(f"{D}/flashed_manifest", "w").write(json.dumps(m))  # v0.5：測試用，記下實際拿來刷的清單
  open(f"{D}/unbootable_b", "w").write("1")
  # v0.4：和真的 agnos.py 一樣先把目標槽標成不可開機（改假 GPT 的 boot_b 屬性）
  g = os.environ.get("C4I_GPT_DEVS")
  if g and os.path.isfile(g):
    import struct
    with open(g, "r+b") as f:
      f.seek(2 * 4096 + 2 * 128 + 48); a = struct.unpack("<Q", f.read(8))[0]
      a = (a | (1 << 55)) & ~(1 << 50) & ~(3 << 48)
      f.seek(2 * 4096 + 2 * 128 + 48); f.write(struct.pack("<Q", a))
  for p in m:
    print(f"Installing {p['name']}: 100", flush=True)
    open(f"{D}/{p['name']}_b.ok", "w").write("ok")
A
    if [ "${4:-}" = rewrite ]; then cat >> common/hardware/comma/agnos.py <<'R'

# 模仿 dplcc 的 restore_partitions：用 base64 藏另一份清單的路徑，刷寫前換掉 manifest 內容
import base64
def restore_partitions(partitions):
  path = base64.b64decode("L2RhdGEvb3BlbnBpbG90L3RpY2kuanNvbg==").decode()
  return partitions if not os.path.exists(path) else json.load(open(path))
def flash_agnos_update(manifest_path):
  update = json.load(open(manifest_path))
  update = restore_partitions(update)
  return update
R
    fi
    if [ "${4:-}" = dplcc ]; then
      # v0.5：和 dplcc @1cd2a94 agnos.py 第 314–337 行同樣的寫法（tizi 不換；其他機型從 agnos_tici.json 換 abl/boot）
      cat >> common/hardware/comma/agnos.py <<'R'

def swap(manifest_path, target_slot_number, cloudlog):
  update = json.load(open(manifest_path))
  update = restore_partitions(update)
  return update

def flash_agnos_update(manifest_path, target_slot_number, cloudlog, standalone=False):
  update = json.load(open(manifest_path))
  update = restore_partitions(update)
  return update

def verify_agnos_update(manifest_path, target_slot_number):
  update = json.load(open(manifest_path))
  update = restore_partitions(update)
  return update

import base64
def restore_partitions(partitions):
  with open(base64.b64decode("L3N5cy9maXJtd2FyZS9kZXZpY2V0cmVlL2Jhc2UvbW9kZWw=").decode('utf-8')) as f:
    if f.read().strip('\x00').split('comma ')[-1] == 'tizi':
      return partitions

  partition_name_to_use = {'abl', 'boot'}
  partitions_to_keep = {}
  agnos_tici_path = ""

  try:
    encoded_path = "L2RhdGEvb3BlbnBpbG90L3N5c3RlbS9oYXJkd2FyZS90aWNpL2Fnbm9zX3RpY2kuanNvbg=="
    agnos_tici_path = base64.b64decode(encoded_path).decode('utf-8')

    with open(agnos_tici_path, 'r') as f:
      tici_partitions = json.load(f)

    partitions_to_keep = { p['name']: p for p in tici_partitions if p.get('name') in partition_name_to_use }

  except (FileNotFoundError, json.JSONDecodeError) as e:
    print(f"Warning: Could not load TICI partition data from {agnos_tici_path}. Error: {e}")
    return partitions

  return [partitions_to_keep.get(p.get('name'), p) for p in partitions]
R
      python3 - "$1" "$thraw" <<'P'
import json, sys
m = [{"name": n, "url": "https://example.invalid/%s-tici/%s.img.xz" % (sys.argv[1], n), "hash": "c" * 64, "hash_raw": "d" * 64,
      "size": 8192, "sparse": False, "full_check": True, "has_ab": True} for n in ("abl", "boot")]
m[1]["hash_raw"] = sys.argv[2]
json.dump(m, open("system/hardware/tici/agnos_tici.json", "w"), indent=1)
P
    fi
    echo "# 讓 import openpilot.* 可以用" > common/hardware/comma/c4fake_dep.py
    ln -s . openpilot
    mkdir -p tools; echo "hello" > README.md
    git add -A; git commit -qm init
    git checkout -qb release-mici; echo "v2" >> README.md; git commit -qam v2
  )
  git clone -q --bare "$w" "$ROOT/repos/$1.git"
  chmod -R a+rX "$ROOT/repos"
}
mkrepo old "20.8-sunnypilot.1"
mkrepo forka "20.8-sunnypilot.1"
mkrepo forkb "21.0"
mkrepo forkc "18.4"   # 比目前舊；boot 映像有 comma mici → v0.3 進階降版檢查會 SUPPORTED
mkrepo forkd "18.4" "comma tici"   # 比目前舊；boot 映像只有 tici → UNSUPPORTED
mkrepo forke "18.4" "comma mici" rewrite   # v0.4：agnos.py 用不認得的方式改 manifest → BLOCKED
mkrepo forkf "18.4" "comma tici" dplcc "comma mici"   # v0.5：dplcc 寫法；原本的 boot 只有 tici，換過的 boot 有 mici → SUPPORTED（OVERRIDE）
mkrepo forkg "18.4" "comma mici" dplcc "comma tici"   # v0.5：dplcc 寫法；原本的 boot 有 mici，但換過的沒有 → UNSUPPORTED
# 目前安裝的版本
git clone -q -b release-mici "$ROOT/repos/old.git" "$ROOT/data/openpilot"
chown -R comma:comma "$ROOT/data/openpilot"
printf '#!/usr/bin/env bash\n\ncd /data/openpilot\nexec ./launch_openpilot.sh\n' > "$ROOT/data/continue.sh"
chmod 777 "$ROOT/dev"
chmod -R 777 "$ROOT/cg" "$ROOT/run"; touch "$ROOT/proc_cgroup"; chmod 666 "$ROOT/proc_cgroup"
# 本機 bare repo 給 comma 讀（git 2.35+ 會拒絕別人擁有的 repo）
chown -R comma:comma "$ROOT/repos"
echo "fake root ready: $ROOT"
