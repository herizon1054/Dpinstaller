#!/usr/bin/env python3
"""c4i_agnos_check.py — 唯讀的 AGNOS manifest 檢查與「另一個槽」驗證工具（C4 安裝器設計 v0.2 第 15 節）

用法（在 C4 上，以 comma 身分）：
  python3 c4i_agnos_check.py check  <manifest.json>
  python3 c4i_agnos_check.py verify <agnos.py 路徑> <manifest.json>
  python3 c4i_agnos_check.py devcheck <manifest.json> <裝置型號> <目前槽的 boot 分割區>
  python3 c4i_agnos_check.py slots [目前的槽 _a|_b]           （v0.4，以 root）
  python3 c4i_agnos_check.py rewrites <agnos.py 路徑>          （v0.4）
  python3 c4i_agnos_check.py effective <agnos.py> <manifest> <型號> <代表 /data/openpilot 的目錄> <輸出.json>（v0.5）
  python3 c4i_agnos_check.py flash <agnos.py> <effective 的輸出.json>   （v0.32，以 comma；會寫另一個槽）
  python3 c4i_agnos_check.py spareinfo <abctl --boot_slot 的結果>   （v0.6，以 root）

check ：只讀 manifest，檢查格式與安全規則，不碰任何分割區。
verify：載入「要安裝的 fork 自己的」agnos.py，只呼叫它的 get_target_slot_number() 和
        verify_partition()，逐一報告另一個槽的每個分割區是否已經刷好且雜湊正確。
        絕不呼叫 flash / swap / abctl --set_active，不寫任何東西。

devcheck（v0.3，給「進階降版」用）：判斷 manifest 的 AGNOS 是否支援這台裝置。
        AGNOS 的 boot 分割區是 mkbootimg 包的 Image-dtb（核心後面直接接上各機型的裝置樹，
        見 agnos-builder 的 build_kernel.sh），裝置樹的 model 字串（comma 4 是「comma mici」）
        會原樣出現在 boot 映像裡。做法：
          1. 對照組：讀「目前正在用的槽」的 boot 分割區（唯讀），必須找得到這台的 model 字串
             和裝置樹標頭；找不到代表這個判斷方法在這台機器上不可靠 → UNKNOWN。
          2. 下載 manifest 裡 boot 的映像（只放在記憶體、邊解壓邊找），核對 hash_raw，
             再找 model 字串 → SUPPORTED / UNSUPPORTED。
        只讀不寫：不寫任何分割區、不存檔。
        devcheck 結束碼：0 SUPPORTED；4 UNSUPPORTED；3 UNKNOWN（對照組失敗）；1 下載或雜湊錯誤。

slots（v0.4）：唯讀讀出 GPT 裡 boot_a / boot_b 的開機屬性（priority、active、retries、success、
        unbootable，位元定義和 abctl 相同），印成中文摘要。只用 os.pread 讀，不寫任何東西。
rewrites（v0.4）：靜態檢查 fork 的 agnos.py 會不會在刷寫或驗證時改掉 manifest 的內容
        （例如 dplcc 的 restore_partitions：用 base64 藏路徑、讀裝置樹型號、換掉 abl/boot）。
        不執行 agnos.py 的任何函式。結束碼 0 = 沒發現；5 = 會改寫（原因印在 REWRITES 行）。
effective（v0.5）：算出這台「實際會刷」的 manifest。fork 不改 manifest → 原樣（KIND PLAIN）；
        fork 是 dplcc 那種 restore_partitions（依機型從 agnos_tici.json 換 abl/boot，只認完全相同的寫法）→
        照它的規則算（KIND OVERRIDE，或這台機型/檔案不換時 KIND PLAIN）；其他改寫方式 → 結束碼 5。
        同樣只做靜態分析，不執行 fork 的程式碼；只寫輸出檔。
spareinfo（v0.6，給「清除舊 AGNOS 槽」用）：唯讀判斷「另一個槽」能不能清除。
        目前開機的槽要同時符合：/proc/cmdline 和 abctl 說的一樣、GPT 是預設槽（active）、已確認開機成功
        （success=1）、沒被標成不可開機；另一個槽不能是預設槽。印出兩個槽的版本（另一個槽用 debugfs -c
        唯讀讀 system 分割區的 /VERSION，讀不到再查 agnos.log）、GPT 狀態、另一個槽 boot 分割區的大小。
        結束碼：0 = 可以清除（RESULT OK）；6 = 拒絕（RESULT REFUSE 原因）；2 = 錯誤。不寫任何東西。

結束碼：0 = 通過；1 = 不通過；2 = 用法或讀檔錯誤。
輸出最後一行是一行 JSON，方便 App 解析。
"""
import importlib.util
import json
import sys

# 只允許這些分割區（comma 與 sunnypilot 的 agnos.json 目前都是這 7 個，且都 has_ab=True）
ALLOWED = {"xbl", "xbl_config", "abl", "aop", "devcfg", "boot", "system"}
REQUIRED_KEYS = {"name", "url", "hash", "hash_raw", "size", "sparse", "full_check", "has_ab"}


def load_manifest(path):
  with open(path) as f:
    m = json.load(f)
  if not isinstance(m, list) or not m:
    raise ValueError("manifest 不是非空的清單")
  return m


def check_manifest(m):
  problems = []
  names = []
  total = 0
  for i, p in enumerate(m):
    if not isinstance(p, dict):
      problems.append(f"第 {i} 項不是物件")
      continue
    missing = REQUIRED_KEYS - p.keys()
    if missing:
      problems.append(f"{p.get('name', i)} 缺少欄位 {sorted(missing)}")
      continue
    name = p["name"]
    names.append(name)
    if name not in ALLOWED:
      problems.append(f"{name} 不在允許清單（只允許 {sorted(ALLOWED)}）")
    if p["has_ab"] is not True:
      problems.append(f"{name} has_ab 不是 True（會寫到沒有 A/B 備份的分割區）")
    for key in ("url",):
      if not str(p[key]).startswith("https://"):
        problems.append(f"{name} 的 {key} 不是 https")
    if "alt" in p and not str(p["alt"].get("url", "")).startswith("https://"):
      problems.append(f"{name} 的 alt.url 不是 https")
    for key in ("hash", "hash_raw"):
      h = str(p[key])
      if len(h) != 64 or any(c not in "0123456789abcdefABCDEF" for c in h):
        problems.append(f"{name} 的 {key} 不是 64 位十六進位")
    if not isinstance(p["size"], int) or p["size"] <= 0:
      problems.append(f"{name} 的 size 不正確")
    else:
      total += p["size"]
  if len(set(names)) != len(names):
    problems.append("分割區名稱重複")
  return problems, names, total


def load_agnos_module(path):
  spec = importlib.util.spec_from_file_location("c4i_target_agnos", path)
  mod = importlib.util.module_from_spec(spec)
  spec.loader.exec_module(mod)  # 只執行模組最上層（定義函式），不會進到 __main__
  for fn in ("get_target_slot_number", "verify_partition"):
    if not hasattr(mod, fn):
      raise AttributeError(f"{path} 沒有 {fn}()，可能是不相容的 agnos.py")
  return mod


FDT_MAGIC = b"\xd0\x0d\xfe\xed"


class Finder:
  """邊讀邊找：跨區塊邊界也找得到 needle，順便數裝置樹標頭。"""
  def __init__(self, needle):
    self.needle = needle
    self.keep = max(len(needle), len(FDT_MAGIC)) - 1
    self.tail = b""
    self.found = False
    self.fdt = 0
    self.total = 0

  def feed(self, chunk):
    buf = self.tail + chunk
    if not self.found and self.needle in buf:
      self.found = True
    # 數 FDT 標頭（只數這一段新出現的，避免和上一段重疊重複計）
    start = 0
    while True:
      i = buf.find(FDT_MAGIC, start)
      if i < 0:
        break
      if i + len(FDT_MAGIC) > len(self.tail):
        self.fdt += 1
      start = i + 1
    self.total += len(chunk)
    self.tail = buf[-self.keep:] if self.keep else b""


def scan_device(path, needle, limit=256 * 1024 * 1024):
  f = Finder(needle)
  with open(path, "rb") as fh:
    while f.total < limit:
      b = fh.read(4 * 1024 * 1024)
      if not b:
        break
      f.feed(b)
  return f


def open_url(url):
  """測試用：C4I_TEST_URL_MAP="https://前綴=/本機目錄/" 時改讀本機檔案（只有電腦上的假 C4 會設）。"""
  import os
  mp = os.environ.get("C4I_TEST_URL_MAP", "")
  if mp and "=" in mp:
    pre, local = mp.split("=", 1)
    if url.startswith(pre):
      fh = open(local + url[len(pre):], "rb")
      return iter(lambda: fh.read(1024 * 1024), b"")
  import requests
  r = requests.get(url, stream=True, headers={"Accept-Encoding": None}, timeout=60)
  r.raise_for_status()
  return r.iter_content(chunk_size=1024 * 1024)


def scan_url(url, needle, hash_raw):
  import hashlib
  import lzma
  f = Finder(needle)
  h = hashlib.sha256()
  d = lzma.LZMADecompressor(format=lzma.FORMAT_AUTO)
  for comp in open_url(url):
    while comp:
      raw = d.decompress(comp, max_length=8 * 1024 * 1024)
      comp = b""
      while True:
        if raw:
          h.update(raw)
          f.feed(raw)
        if d.eof or d.needs_input:
          break
        raw = d.decompress(b"", max_length=8 * 1024 * 1024)
    if d.eof:
      break
  return f, h.hexdigest() == str(hash_raw).lower()


def devcheck(argv):
  if len(argv) < 5:
    print(__doc__)
    return 2
  manifest_path, model, control = argv[2], argv[3].strip("\x00 \n"), argv[4]
  out = {"mode": "devcheck", "model": model}
  if not model:
    out.update(result="UNKNOWN", error="讀不到這台的裝置型號")
    print(json.dumps(out, ensure_ascii=False))
    return 3
  needle = model.encode()
  try:
    m = load_manifest(manifest_path)
  except Exception as e:
    out.update(result="ERROR", error=f"讀取 manifest 失敗：{e}")
    print(json.dumps(out, ensure_ascii=False))
    return 1
  problems, _, _ = check_manifest(m)
  if problems:
    out.update(result="ERROR", error="manifest 不符合安全規則", problems=problems)
    print(json.dumps(out, ensure_ascii=False))
    return 1
  boots = [p for p in m if p.get("name") == "boot"]
  if len(boots) != 1:
    out.update(result="ERROR", error="manifest 裡沒有唯一的 boot 分割區")
    print(json.dumps(out, ensure_ascii=False))
    return 1
  boot = boots[0]

  # 1. 對照組：目前的槽
  try:
    c = scan_device(control, needle)
  except Exception as e:
    out.update(result="UNKNOWN", error=f"讀不到目前槽的 boot 分割區：{e}")
    print(json.dumps(out, ensure_ascii=False))
    return 3
  out["control"] = {"path": control, "bytes": c.total, "found": c.found, "fdt": c.fdt}
  print(f"CONTROL {control} bytes={c.total} model_found={c.found} fdt={c.fdt}", flush=True)
  if not c.found or c.fdt == 0:
    out.update(result="UNKNOWN", error="目前槽的 boot 映像裡找不到這台的型號字串，這個判斷方法在這台機器上不可靠")
    print(json.dumps(out, ensure_ascii=False))
    return 3

  # 2. 目標 AGNOS 的 boot 映像
  url = boot.get("url")
  try:
    t, hash_ok = scan_url(url, needle, boot.get("hash_raw"))
  except Exception as e:
    out.update(result="ERROR", error=f"下載或解壓 boot 映像失敗：{e}")
    print(json.dumps(out, ensure_ascii=False))
    return 1
  out["target"] = {"url": url, "bytes": t.total, "found": t.found, "fdt": t.fdt, "hash_ok": hash_ok}
  print(f"TARGET {url} bytes={t.total} model_found={t.found} fdt={t.fdt} hash_ok={hash_ok}", flush=True)
  if not hash_ok:
    out.update(result="ERROR", error="下載的 boot 映像雜湊和 manifest 不符")
    print(json.dumps(out, ensure_ascii=False))
    return 1
  if t.found and t.fdt > 0:
    out["result"] = "SUPPORTED"
    print(json.dumps(out, ensure_ascii=False))
    return 0
  out["result"] = "UNSUPPORTED"
  print(json.dumps(out, ensure_ascii=False))
  return 4


# ---- v0.4：GPT 開機屬性（唯讀） ----
# 位元和 agnos-builder 的 abctl 相同：PRIORITY 48-49、ACTIVE 50、RETRIES 51-53、SUCCESS 54、UNBOOTABLE 55
def read_boot_slots(devs=None):
  import glob
  import os
  import struct
  pattern = os.environ.get("C4I_GPT_DEVS", "/dev/sd[a-h]")
  out = {}
  for d in sorted(devs or glob.glob(pattern)):
    try:
      f = os.open(d, os.O_RDONLY)
    except OSError:
      continue
    try:
      for ss in (4096, 512):
        h = os.pread(f, ss, ss)
        if h[:8] == b"EFI PART":
          break
      else:
        continue
      start, count, esz = struct.unpack_from("<QII", h, 72)
      if count > 512 or esz < 128 or esz > 1024:
        continue
      e = os.pread(f, count * esz, start * ss)
      for i in range(count):
        x = e[i * esz:(i + 1) * esz]
        n = x[56:128].decode("utf-16le", "ignore").split("\0")[0]
        if n in ("boot_a", "boot_b") and n not in out:
          a = struct.unpack_from("<Q", x, 48)[0]
          out[n] = {"dev": d, "priority": (a >> 48) & 3, "active": (a >> 50) & 1, "retries": (a >> 51) & 7,
                    "success": (a >> 54) & 1, "unbootable": (a >> 55) & 1}
    finally:
      os.close(f)
  return out


def slot_zh(name, a, current=None):
  suf = name[-2:]
  if a["unbootable"]:
    t = "不可開機"
  elif a["active"] and a["success"]:
    t = "預設開這個槽，已確認正常"
  elif a["active"]:
    t = f"預設開這個槽，還沒確認成功（剩 {a['retries']} 次嘗試）"
  else:
    t = "可開機，但不是預設"
  if current == suf:
    t += "（目前使用中）"
  return f"{suf}：{t}"


def slots(argv):
  current = argv[2] if len(argv) > 2 and argv[2] in ("_a", "_b") else None
  s = read_boot_slots()
  for n in ("boot_a", "boot_b"):
    if n in s:
      a = s[n]
      print(f"SLOT {n} dev={a['dev']} priority={a['priority']} active={a['active']} retries={a['retries']} "
            f"success={a['success']} unbootable={a['unbootable']}")
  if len(s) < 2:
    print("SUMMARY 讀不到 GPT 的槽狀態")
    print(json.dumps({"ok": False, "mode": "slots", "slots": s}, ensure_ascii=False))
    return 1
  summary = "；".join(slot_zh(n, s[n], current) for n in ("boot_a", "boot_b"))
  print("SUMMARY " + summary)
  print(json.dumps({"ok": True, "mode": "slots", "current": current, "slots": s, "summary": summary}, ensure_ascii=False))
  return 0


# ---- v0.6：清除舊 AGNOS 槽之前的唯讀判斷 ----
import re as _re
_VER_RE = _re.compile(r"^[0-9A-Za-z][0-9A-Za-z._+-]{0,39}$")


def _cmdline_slot():
  import os
  try:
    t = open(os.environ.get("C4I_CMDLINE", "/proc/cmdline")).read()
  except OSError:
    return None
  for a in t.split():
    if a in ("androidboot.slot_suffix=_a", "androidboot.slot_suffix=_b"):
      return a[-2:]
  return None


def _read_version_file():
  import os
  try:
    v = open(os.environ.get("C4I_VERSION_FILE", "/VERSION")).read().strip()
  except OSError:
    return ""
  return v if _VER_RE.match(v) else ""


def _spare_version(spare):
  """另一個槽的 AGNOS 版本：先用 debugfs -c（唯讀、不載入日誌）讀 system 分割區的 /VERSION，讀不到再查 agnos.log。"""
  import os
  import subprocess
  dev = os.path.join(os.environ.get("C4I_SYSDEV_DIR", "/dev/disk/by-partlabel"), "system" + spare)
  if os.path.exists(dev):
    try:
      r = subprocess.run(["debugfs", "-c", "-R", "cat /VERSION", dev], capture_output=True, timeout=30)
      v = r.stdout.decode("utf-8", "replace").strip().splitlines()
      v = v[0].strip() if v else ""
      if r.returncode == 0 and _VER_RE.match(v):
        return v, "system" + spare + " 的 /VERSION（debugfs 唯讀）"
    except (OSError, subprocess.SubprocessError):
      pass
  # 安裝器刷 AGNOS 時會在 agnos.log 記「current=版本」和「目前的槽 _x」：沒被刷的那個槽就是這個版本
  try:
    log = open(os.path.join(os.environ.get("C4I_ROOT", os.environ.get("C4I_DATA", "/data") + "/c4i"), "agnos.log"),
               encoding="utf-8", errors="replace").read()
  except OSError:
    log = ""
  found = None
  cur = None
  for line in log.splitlines():
    m = _re.search(r"\bcurrent=(\S+) target=", line)
    if m:
      cur = m.group(1)
    m = _re.search(r"目前的槽 (_a|_b)\b", line)
    if m and cur:
      found = (m.group(1), cur)
  if found and found[0] == spare and _VER_RE.match(found[1]):
    return found[1], "安裝器上次刷 AGNOS 時的 agnos.log"
  return "", "讀不到"


def _dev_size(path):
  import os
  f = os.open(path, os.O_RDONLY)
  try:
    return os.lseek(f, 0, os.SEEK_END)
  finally:
    os.close(f)


def spareinfo(argv):
  import os
  abctl_slot = argv[2] if len(argv) > 2 else ""
  out = {"mode": "spareinfo"}
  try:
    cmd = _cmdline_slot()
    s = read_boot_slots()
    cur_ver = _read_version_file()
  except Exception as e:
    print(json.dumps({"ok": False, "mode": "spareinfo", "error": str(e)}, ensure_ascii=False))
    return 2

  def refuse(why):
    print("RESULT REFUSE " + why)
    out.update(ok=False, result="REFUSE", reason=why)
    print(json.dumps(out, ensure_ascii=False))
    return 6

  for n in ("boot_a", "boot_b"):
    if n in s:
      a = s[n]
      print(f"SLOT {n} dev={a['dev']} priority={a['priority']} active={a['active']} retries={a['retries']} "
            f"success={a['success']} unbootable={a['unbootable']}")
  out["slots"] = s
  if abctl_slot not in ("_a", "_b"):
    return refuse(f"abctl 讀不到目前開機的槽（{abctl_slot or '空白'}）")
  if cmd is None:
    return refuse("/proc/cmdline 裡沒有 androidboot.slot_suffix，無法確認目前開機的槽")
  if cmd != abctl_slot:
    return refuse(f"/proc/cmdline 說目前開的是 {cmd}，abctl 說是 {abctl_slot}，兩邊不一致")
  cur = cmd
  spare = "_b" if cur == "_a" else "_a"
  out.update(current=cur, spare=spare, current_version=cur_ver)
  print(f"CUR {cur}")
  print(f"SPARE {spare}")
  print(f"CURVER {cur_ver}")
  if len(s) < 2:
    return refuse("讀不到 GPT 裡 boot_a / boot_b 的開機屬性")
  print("SUMMARY " + "；".join(slot_zh(n, s[n], cur) for n in ("boot_a", "boot_b")))
  c, o = s["boot" + cur], s["boot" + spare]
  sv, src = _spare_version(spare)
  out.update(spare_version=sv, spare_version_source=src)
  print(f"SPAREVER {sv or '?'}")
  print(f"SPAREVERSRC {src}")
  bdir = os.environ.get("C4I_BOOTDEV_DIR", "/dev/disk/by-partlabel")
  bdev, cdev = os.path.join(bdir, "boot" + spare), os.path.join(bdir, "boot" + cur)
  try:
    bsize = _dev_size(bdev)
  except OSError:
    bsize = -1
  out.update(boot_dev=bdev, boot_bytes=bsize)
  print(f"BOOTDEV {bdev} {bsize}")
  if not cur_ver:
    return refuse("讀不到 /VERSION")
  if c["unbootable"]:
    return refuse(f"目前開機的 {cur} 在 GPT 被標成不可開機，狀態不正常")
  if not c["active"]:
    return refuse(f"目前開機的 {cur} 不是預設槽（GPT active=0）；可能剛切過槽還沒重開機，或是開機失敗退回來的")
  if not c["success"]:
    return refuse(f"目前開機的 {cur} 還沒確認開機成功（GPT success=0）；等 openpilot 正常啟動一次後再試")
  if c["priority"] < 1:
    return refuse(f"目前開機的 {cur} 的開機優先順序是 0，狀態不正常")
  if o["active"]:
    return refuse(f"另一個槽 {spare} 被設成預設槽（下次開機會開它）；先重開機確認開進哪個槽再說")
  if bsize > 0 and os.path.realpath(bdev) == os.path.realpath(cdev):
    return refuse(f"boot{spare} 和 boot{cur} 指到同一個裝置")
  out["already_unbootable"] = bool(o["unbootable"])
  print(f"ALREADY {1 if o['unbootable'] else 0}")
  print("RESULT OK")
  out.update(ok=True, result="OK")
  print(json.dumps(out, ensure_ascii=False))
  return 0


# ---- v0.4：fork 的 agnos.py 會不會在刷寫時改掉 manifest（靜態檢查，不執行） ----
FLASH_FUNCS = ("flash_agnos_update", "verify_agnos_update", "swap")


def _rewrite_entries(src):
  """回傳 [(行號, 原因, 是否為「x = restore_partitions(x)」)]。只做靜態分析，不執行。"""
  import ast
  tree = ast.parse(src)
  out = []
  manifest_consts = set()
  for node in ast.walk(tree):
    if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == "AGNOS_MANIFEST_FILE" for t in node.targets):
      if isinstance(node.value, ast.Constant) and isinstance(node.value.value, str):
        manifest_consts.add(node.value.value)
  for node in ast.walk(tree):
    if isinstance(node, ast.Call):
      fn = node.func
      name = fn.attr if isinstance(fn, ast.Attribute) else (fn.id if isinstance(fn, ast.Name) else "")
      if name in ("b64decode", "decodebytes", "urlsafe_b64decode"):
        out.append((node.lineno, f"第 {node.lineno} 行用 base64 解出隱藏的字串（常用來藏另一份分割區清單的路徑）", False))
    if isinstance(node, ast.Constant) and isinstance(node.value, str):
      v = node.value
      if "devicetree" in v:
        out.append((node.lineno, f"第 {node.lineno} 行讀裝置樹（依機型改變要刷的內容）", False))
      elif v.endswith(".json") and v not in manifest_consts and "/" in v:
        out.append((node.lineno, f"第 {node.lineno} 行另外讀取 {v}", False))
  for fn in ast.walk(tree):
    if not isinstance(fn, ast.FunctionDef) or fn.name not in FLASH_FUNCS:
      continue
    loaded = set()
    for st in ast.walk(fn):
      if isinstance(st, ast.Assign) and isinstance(st.value, ast.Call):
        c = st.value.func
        cname = c.attr if isinstance(c, ast.Attribute) else (c.id if isinstance(c, ast.Name) else "")
        tnames = [t.id for t in st.targets if isinstance(t, ast.Name)]
        if cname in ("load", "loads") and tnames and not (set(tnames) & loaded):
          loaded.update(tnames)
          continue
        if set(tnames) & loaded:
          via = (isinstance(c, ast.Name) and c.id == "restore_partitions" and len(st.targets) == 1
                 and len(st.value.args) == 1 and not st.value.keywords
                 and isinstance(st.value.args[0], ast.Name) and st.value.args[0].id == tnames[0])
          out.append((st.lineno, f"{fn.name}()（第 {st.lineno} 行）讀完 manifest 後又用 {cname}() 換掉內容", via))
  seen, res = set(), []
  for e in out:
    if e[1] not in seen:
      seen.add(e[1])
      res.append(e)
  return res


def find_rewrites(src):
  return [r for _, r, _ in _rewrite_entries(src)]


# ---- v0.5：認出 dplcc 的 restore_partitions 寫法，算出這台實際會刷的 manifest ----
# dplcc @1cd2a94 system/hardware/tici/agnos.py 第 315–337 行：
#   讀 /sys/firmware/devicetree/base/model，取「comma 」後面的字；等於 tizi 就原樣回傳；
#   否則從 /data/openpilot/system/hardware/tici/agnos_tici.json 拿 abl、boot 換掉同名的項目；
#   那個檔案不存在或不是 JSON 就原樣回傳。
# 只認「完全是這個樣子」的寫法；其他任何改寫方式一律當成不明（降版擋下）。
DT_MODEL_PATH = "/sys/firmware/devicetree/base/model"
OP_ROOT = "/data/openpilot"
OVERRIDE_OK_NAMES = {"abl", "boot"}
_OVR_CALLS = {"open", "b64decode", "decode", "read", "strip", "split", "load", "get", "print"}


def _b64text(s):
  import base64
  try:
    return base64.b64decode(s, validate=True).decode("utf-8")
  except Exception:
    return None


# v0.32：dp1.0 @08edf7c 起的 restore_partitions：只有 tici 換 abl/boot；清單讀不到或缺項目就丟 RuntimeError（不刷）。
# 整個函式的語法樹要和這份一模一樣才認得（註解不算），只有 base64 的清單路徑可以不同。
_STRICT_TICI = '''
def restore_partitions(partitions):
  with open(base64.b64decode("L3N5cy9maXJtd2FyZS9kZXZpY2V0cmVlL2Jhc2UvbW9kZWw=").decode('utf-8')) as f:
    if 'tici' not in f.read():
      return partitions
  partition_name_to_use = {'abl', 'boot'}
  partitions_to_keep = {}
  agnos_tici_path = ""
  try:
    encoded_path = "@PATH@"
    agnos_tici_path = base64.b64decode(encoded_path).decode('utf-8')
    with open(agnos_tici_path, 'r') as f:
      tici_partitions = json.load(f)
    partitions_to_keep = { p['name']: p for p in tici_partitions if p.get('name') in partition_name_to_use }
  except (OSError, ValueError) as e:
    raise RuntimeError(f"Could not load the comma three partitions from {agnos_tici_path}, not flashing: {e}") from e
  missing = partition_name_to_use - partitions_to_keep.keys()
  if missing:
    raise RuntimeError(f"{agnos_tici_path} has no {sorted(missing)}, not flashing")
  return [partitions_to_keep.get(p.get('name'), p) for p in partitions]
'''


def _match_strict_tici(src, tree):
  """v0.32：認得就回傳 info（strict=True），不是這個寫法回傳 None。"""
  import ast
  fns = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == "restore_partitions"]
  if len(fns) != 1:
    return None
  fn = fns[0]
  enc = [n.value.value for n in ast.walk(fn) if isinstance(n, ast.Assign) and len(n.targets) == 1
         and isinstance(n.targets[0], ast.Name) and n.targets[0].id == "encoded_path"
         and isinstance(n.value, ast.Constant) and isinstance(n.value.value, str)]
  hidden = _b64text(enc[0]) if len(enc) == 1 else None
  if not hidden or not (hidden.startswith(OP_ROOT + "/") and hidden.endswith(".json") and ".." not in hidden):
    return None
  if ast.dump(fn) != ast.dump(ast.parse(_STRICT_TICI.replace("@PATH@", enc[0])).body[0]):
    return None
  for line, _, via in _rewrite_entries(src):
    if not (fn.lineno <= line <= (fn.end_lineno or fn.lineno)) and not via:
      return None
  return {"hidden": hidden, "names": ["abl", "boot"], "skip": ["tizi", "mici"], "strict": True,
          "func": f"restore_partitions()（第 {fn.lineno}–{fn.end_lineno} 行）"}


def match_tici_override(src):
  """認得就回傳 ({hidden, names, skip, func}, None)，否則 (None, 原因)。不執行任何 fork 程式碼。"""
  import ast
  tree = ast.parse(src)
  strict = _match_strict_tici(src, tree)
  if strict:
    return strict, None
  fns = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == "restore_partitions"]
  if len(fns) != 1:
    return None, "找不到（或不只一個）最上層的 restore_partitions()"
  fn = fns[0]
  a = fn.args
  if len(a.args) != 1 or a.vararg or a.kwarg or a.kwonlyargs or a.posonlyargs or fn.decorator_list:
    return None, "restore_partitions() 的參數或裝飾器不是已知的樣子"
  arg = a.args[0].arg
  paths, names, skip = set(), None, []
  # 函式裡「變數 = 固定字串」只出現一次的，b64decode(變數) 也當成固定字串（dplcc 第 325–326 行就是這樣）
  consts, multi = {}, set()
  for n in ast.walk(fn):
    if isinstance(n, ast.Assign):
      for t in n.targets:
        if isinstance(t, ast.Name):
          if t.id in consts or t.id in multi:
            multi.add(t.id); consts.pop(t.id, None)
          elif isinstance(n.value, ast.Constant) and isinstance(n.value.value, str):
            consts[t.id] = n.value.value
          else:
            multi.add(t.id)
  for n in ast.walk(fn):
    if isinstance(n, (ast.Import, ast.ImportFrom, ast.Global, ast.Nonlocal, ast.Lambda, ast.Delete,
                      ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.While, ast.Await,
                      ast.Yield, ast.YieldFrom, ast.AugAssign)) and n is not fn:
      return None, f"restore_partitions() 第 {getattr(n, 'lineno', '?')} 行有不在已知寫法裡的語法"
    if isinstance(n, ast.Assign) and not all(isinstance(t, ast.Name) for t in n.targets):
      return None, f"restore_partitions() 第 {n.lineno} 行改寫了別的物件"
    if isinstance(n, ast.Call):
      f = n.func
      nm = f.attr if isinstance(f, ast.Attribute) else (f.id if isinstance(f, ast.Name) else None)
      if nm not in _OVR_CALLS:
        return None, f"restore_partitions() 第 {n.lineno} 行呼叫了 {nm}()"
      if nm == "b64decode":
        x = n.args[0] if len(n.args) == 1 and not n.keywords else None
        if isinstance(x, ast.Constant) and isinstance(x.value, str):
          val = x.value
        elif isinstance(x, ast.Name) and x.id in consts:
          val = consts[x.id]
        else:
          return None, f"restore_partitions() 第 {n.lineno} 行的 base64 不是固定字串"
        d = _b64text(val)
        if d is None:
          return None, f"restore_partitions() 第 {n.lineno} 行的 base64 解不開"
        paths.add(d)
    if isinstance(n, ast.Constant) and isinstance(n.value, str) and n.value.startswith("/"):
      paths.add(n.value)
    if isinstance(n, ast.Set):
      vals = [e.value for e in n.elts if isinstance(e, ast.Constant) and isinstance(e.value, str)]
      if len(vals) != len(n.elts) or names is not None:
        return None, f"restore_partitions() 第 {n.lineno} 行的分割區名單不是已知的樣子"
      names = set(vals)
    if isinstance(n, ast.Compare) and len(n.ops) == 1 and isinstance(n.ops[0], ast.In):
      # 只允許 p.get('name') in 名單變數（dplcc 第 331 行）
      if not (len(n.comparators) == 1 and isinstance(n.comparators[0], ast.Name)):
        return None, f"restore_partitions() 第 {n.lineno} 行的比對不是已知的樣子"
      continue
    if isinstance(n, ast.Compare):
      ok = (len(n.ops) == 1 and isinstance(n.ops[0], ast.Eq) and len(n.comparators) == 1
            and isinstance(n.comparators[0], ast.Constant) and isinstance(n.comparators[0].value, str))
      left = n.left
      ok = ok and (isinstance(left, ast.Subscript) and isinstance(left.value, ast.Call)
                   and isinstance(left.value.func, ast.Attribute) and left.value.func.attr == "split"
                   and len(left.value.args) == 1 and isinstance(left.value.args[0], ast.Constant)
                   and left.value.args[0].value == "comma ")
      sl = left.slice if ok else None
      ok = ok and isinstance(sl, ast.UnaryOp) and isinstance(sl.op, ast.USub) and isinstance(sl.operand, ast.Constant) and sl.operand.value == 1
      if not ok:
        return None, f"restore_partitions() 第 {n.lineno} 行的機型判斷不是已知的樣子"
      skip.append(n.comparators[0].value)
    if isinstance(n, ast.If):
      if not (len(n.body) == 1 and isinstance(n.body[0], ast.Return) and isinstance(n.body[0].value, ast.Name)
              and n.body[0].value.id == arg and not n.orelse and isinstance(n.test, ast.Compare)):
        return None, f"restore_partitions() 第 {n.lineno} 行的條件不是「這個機型就原樣回傳」"
  last = fn.body[-1] if fn.body else None
  lc = last.value if isinstance(last, ast.Return) else None
  if not (isinstance(lc, ast.ListComp) and len(lc.generators) == 1 and isinstance(lc.generators[0].iter, ast.Name)
          and lc.generators[0].iter.id == arg and not lc.generators[0].ifs and isinstance(lc.elt, ast.Call)
          and isinstance(lc.elt.func, ast.Attribute) and lc.elt.func.attr == "get"):
    return None, "restore_partitions() 最後不是「依名稱換掉同名項目」"
  hidden = [p for p in paths if p != DT_MODEL_PATH]
  if DT_MODEL_PATH not in paths or len(hidden) != 1:
    return None, f"restore_partitions() 讀的路徑不是已知的兩個（{sorted(paths)}）"
  hidden = hidden[0]
  if not (hidden.startswith(OP_ROOT + "/") and hidden.endswith(".json") and ".." not in hidden):
    return None, f"另一份清單的路徑不在 {OP_ROOT} 裡：{hidden}"
  if not names or not names <= OVERRIDE_OK_NAMES:
    return None, f"會換掉的分割區不是 abl/boot（{sorted(names or [])}）"
  if not skip:
    return None, "找不到機型判斷"
  # restore_partitions 以外的改寫跡象，只允許「x = restore_partitions(x)」這種呼叫
  for line, why, via in _rewrite_entries(src):
    if not (fn.lineno <= line <= (fn.end_lineno or fn.lineno)) and not via:
      return None, why
  return {"hidden": hidden, "names": sorted(names), "skip": skip, "func": f"restore_partitions()（第 {fn.lineno}–{fn.end_lineno} 行）"}, None


def model_short(model):
  return model.strip("\x00").split("comma ")[-1]


def effective(argv):
  """effective <agnos.py> <manifest.json> <裝置型號> <代表 /data/openpilot 的目錄> <輸出.json>
  照 fork 自己的 restore_partitions 規則算出「這台會刷的 manifest」並寫到輸出檔。
  結束碼：0 = 算好了（KIND PLAIN 或 OVERRIDE）；5 = fork 會用不認得的方式改 manifest；2 = 錯誤。"""
  if len(argv) < 7:
    print(effective.__doc__)
    return 2
  agnos_py, manifest_path, model, root, out = argv[2:7]
  try:
    src = open(agnos_py, encoding="utf-8", errors="replace").read()
    m = load_manifest(manifest_path)
    entries = _rewrite_entries(src)
  except Exception as e:
    print(json.dumps({"ok": False, "mode": "effective", "error": f"讀取失敗：{e}"}, ensure_ascii=False))
    return 2
  info, why = (None, None)
  kind, note, replaced, hidden = "PLAIN", "agnos.py 不會改 manifest", [], ""
  if entries:
    try:
      info, why = match_tici_override(src)
    except Exception as e:
      info, why = None, f"解析失敗：{e}"
    if info is None:
      for _, r, _ in entries:
        print("REWRITES " + r)
      print("UNKNOWN " + why)
      print(json.dumps({"ok": False, "mode": "effective", "kind": "UNKNOWN", "why": why}, ensure_ascii=False))
      return 5
    hidden = info["hidden"]
    print(f"PATTERN tici-override {info['func']} names={','.join(info['names'])} skip={','.join(info['skip'])}")
    print(f"HIDDEN {hidden}")
    if info.get("strict"):
      print("STRICT 1")
    short = model_short(model)
    local = root.rstrip("/") + hidden[len(OP_ROOT):]
    if short in info["skip"] or (info.get("strict") and "tici" not in model):
      note = f"這台是 {short}，fork 不換 abl/boot，照傳給它的 manifest 刷"
    else:
      try:
        with open(local) as f:
          extra = json.load(f)
      except (FileNotFoundError, json.JSONDecodeError) as e:
        if info.get("strict"):   # 這種寫法讀不到清單就不刷；不能當成「照原本的刷」
          print(json.dumps({"ok": False, "mode": "effective", "error": f"{local} 不存在或讀不了，fork 規定不能刷（{e}）"}, ensure_ascii=False))
          return 2
        extra = None
        note = f"{local} 不存在或讀不了（{type(e).__name__}），fork 不會換任何分割區，照傳給它的 manifest 刷"
      except Exception as e:
        print(json.dumps({"ok": False, "mode": "effective", "error": f"讀 {local} 失敗：{e}"}, ensure_ascii=False))
        return 2
      if extra is not None:
        if not isinstance(extra, list) or not all(isinstance(p, dict) for p in extra):
          print(json.dumps({"ok": False, "mode": "effective", "error": f"{local} 格式不對（fork 自己也會當掉）"}, ensure_ascii=False))
          return 2
        keep = {p["name"]: p for p in extra if p.get("name") in set(info["names"])}
        if info.get("strict") and set(info["names"]) - keep.keys():
          print(json.dumps({"ok": False, "mode": "effective", "error": f"{local} 缺少 {sorted(set(info['names']) - keep.keys())}"}, ensure_ascii=False))
          return 2
        new = [keep.get(p.get("name"), p) for p in m]
        for a, b in zip(m, new):
          if a != b:
            replaced.append(b.get("name"))
            print(f"EFFECTIVE {b.get('name')} {str(a.get('hash_raw'))[:12]} -> {str(b.get('hash_raw'))[:12]} size={b.get('size')}")
        m = new
        if replaced:
          kind = "OVERRIDE"
          note = f"這台是 {short}，fork 會用 {hidden} 的 {'、'.join(replaced)}"
        else:
          note = f"{local} 裡沒有要換的分割區，照傳給它的 manifest 刷"
  with open(out + ".tmp", "w") as f:
    json.dump(m, f, indent=1)
    f.write("\n")
  import os
  os.replace(out + ".tmp", out)
  print(f"KIND {kind}")
  print(f"NOTE {note}")
  print(json.dumps({"ok": True, "mode": "effective", "kind": kind, "replaced": replaced, "hidden": hidden, "note": note}, ensure_ascii=False))
  return 0


def flash(argv):
  """flash <agnos.py> <effective 算出的 manifest>
  v0.32：用 fork 自己的 agnos.py 刷另一個槽（不切槽）。manifest 已經是這台實際要刷的內容，所以把
  restore_partitions 換成「原樣回傳」，不再去讀目前的 /data/openpilot：那是舊版，常常沒有 agnos_tici.json，
  dp1.0 的 agnos.py 在 C3 上會因此直接停止。只給 effective 印出 STRICT 1 的寫法用。"""
  if len(argv) < 4:
    print(flash.__doc__)
    return 2
  import logging
  problems, _, _ = check_manifest(load_manifest(argv[3]))
  if problems:
    print("PROBLEM " + "；".join(problems))
    return 1
  with open(argv[2], encoding="utf-8") as f:
    info, why = match_tici_override(f.read())
  if info is None or not info.get("strict"):
    print("UNKNOWN " + (why or "不是 dp1.0 新版的寫法"))
    return 5
  logging.basicConfig(level=logging.INFO)
  agnos = load_agnos_module(argv[2])
  agnos.restore_partitions = lambda partitions: partitions
  agnos.flash_agnos_update(argv[3], agnos.get_target_slot_number(), logging.getLogger("agnos"), standalone=True)
  return 0


def rewrites(argv):
  if len(argv) < 3:
    print(__doc__)
    return 2
  try:
    src = open(argv[2], encoding="utf-8", errors="replace").read()
    reasons = find_rewrites(src)
  except Exception as e:
    print(json.dumps({"ok": False, "mode": "rewrites", "error": f"讀取或解析 agnos.py 失敗：{e}"}, ensure_ascii=False))
    return 2
  for r in reasons:
    print("REWRITES " + r)
  print(json.dumps({"ok": not reasons, "mode": "rewrites", "reasons": reasons}, ensure_ascii=False))
  return 0 if not reasons else 5


def main(argv):
  if len(argv) >= 2 and argv[1] == "devcheck":
    return devcheck(argv)
  if len(argv) >= 2 and argv[1] == "slots":
    return slots(argv)
  if len(argv) >= 2 and argv[1] == "rewrites":
    return rewrites(argv)
  if len(argv) >= 2 and argv[1] == "effective":
    return effective(argv)
  if len(argv) >= 2 and argv[1] == "flash":
    return flash(argv)
  if len(argv) >= 2 and argv[1] == "spareinfo":
    return spareinfo(argv)
  if len(argv) < 3 or argv[1] not in ("check", "verify"):
    print(__doc__)
    return 2
  mode = argv[1]
  manifest_path = argv[2] if mode == "check" else (argv[3] if len(argv) > 3 else None)
  if manifest_path is None:
    print(__doc__)
    return 2
  try:
    m = load_manifest(manifest_path)
  except Exception as e:
    print(json.dumps({"ok": False, "mode": mode, "error": f"讀取 manifest 失敗：{e}"}, ensure_ascii=False))
    return 2

  problems, names, total = check_manifest(m)
  for p in problems:
    print(f"PROBLEM {p}")
  if mode == "check":
    print(json.dumps({"ok": not problems, "mode": "check", "partitions": names,
                      "uncompressed_bytes": total, "problems": problems}, ensure_ascii=False))
    return 0 if not problems else 1

  if problems:
    print(json.dumps({"ok": False, "mode": "verify", "problems": problems}, ensure_ascii=False))
    return 1
  try:
    agnos = load_agnos_module(argv[2])
    slot = agnos.get_target_slot_number()
  except Exception as e:
    print(json.dumps({"ok": False, "mode": "verify", "error": f"載入 agnos.py 失敗：{e}"}, ensure_ascii=False))
    return 2

  results = {}
  for p in m:
    try:
      results[p["name"]] = bool(agnos.verify_partition(slot, p))
    except Exception as e:
      results[p["name"]] = False
      print(f"ERROR {p['name']}: {e}")
    print(f"VERIFY {p['name']} slot={slot} {'OK' if results[p['name']] else 'NOT_READY'}")
  ok = all(results.values())
  print(json.dumps({"ok": ok, "mode": "verify", "target_slot": slot, "results": results}, ensure_ascii=False))
  return 0 if ok else 1


if __name__ == "__main__":
  sys.exit(main(sys.argv))
