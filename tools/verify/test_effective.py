#!/usr/bin/env python3
"""v0.5：c4i_agnos_check.py effective 的單元測試（不需要 C4）。
用法：python3 -I test_effective.py <c4i_agnos_check.py> [真的 dplcc agnos.py] [真的 agnos.json] [真的 agnos_tici.json]
做法：把「和 dplcc 一樣寫法」的 restore_partitions 實際執行（假的 open），和 effective 的結果比對；
     再把寫法改掉一點點，確認 effective 一律判成不認得（結束碼 5）。"""
import ast, base64, builtins, io, json, os, subprocess, sys, tempfile

CHECK = sys.argv[1]
passed = 0
def ok(cond, msg):
  global passed
  if not cond:
    print("FAIL", msg); sys.exit(1)
  passed += 1; print("ok  ", msg)

DPLCC_LIKE = '''import json, base64
def flash_agnos_update(manifest_path, target_slot_number, cloudlog, standalone=False):
  update = json.load(open(manifest_path))
  update = restore_partitions(update)
  return update

def restore_partitions(partitions):
  with open(base64.b64decode("L3N5cy9maXJtd2FyZS9kZXZpY2V0cmVlL2Jhc2UvbW9kZWw=").decode('utf-8')) as f:
    if f.read().strip('\\x00').split('comma ')[-1] == 'tizi':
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
'''
HIDDEN = "/data/openpilot/system/hardware/tici/agnos_tici.json"

def entry(n, h):
  return {"name": n, "url": f"https://x.invalid/{n}-{h}.img.xz", "hash": h * 64, "hash_raw": h * 64, "size": 4096,
          "sparse": False, "full_check": True, "has_ab": True}

td = tempfile.mkdtemp()
def w(name, data):
  p = os.path.join(td, name); os.makedirs(os.path.dirname(p), exist_ok=True)
  open(p, "w").write(data if isinstance(data, str) else json.dumps(data)); return p

def run(src_path, manifest, model, root):
  out = os.path.join(td, "out.json")
  if os.path.exists(out): os.remove(out)
  r = subprocess.run([sys.executable, "-I", CHECK, "effective", src_path, manifest, model, root, out], capture_output=True, text=True)
  res = json.load(open(out)) if r.returncode == 0 else None
  kind = [l[5:] for l in r.stdout.splitlines() if l.startswith("KIND ")]
  return r.returncode, (kind[0] if kind else None), res, r.stdout

def real(src, manifest, model, tici_path):
  """實際執行 fork 的 restore_partitions（只換掉 open 和 print）。"""
  tree = ast.parse(src)
  fn = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == "restore_partitions"][0]
  ro = builtins.open
  def op(p, *a, **k):
    if p == "/sys/firmware/devicetree/base/model": return io.StringIO(model + "\0")
    if p == HIDDEN:
      if tici_path is None: raise FileNotFoundError(p)
      return ro(tici_path, *a, **k)
    raise AssertionError("unexpected open " + p)
  g = {"json": json, "base64": base64, "open": op, "print": lambda *a, **k: None}
  exec(compile(ast.Module(body=[fn], type_ignores=[]), "x", "exec"), g)
  return g["restore_partitions"](json.load(ro(manifest)))

def differential(src_path, manifest, tici, label):
  src = open(src_path).read()
  root = os.path.join(td, "root-" + label); hp = root + HIDDEN[len("/data/openpilot"):]
  os.makedirs(os.path.dirname(hp), exist_ok=True); open(hp, "w").write(open(tici).read())
  for model in ("comma mici", "comma tici", "comma tizi"):
    for present in (True, False):
      rc, kind, res, out = run(src_path, manifest, model, root if present else os.path.join(td, "nope"))
      ok(rc == 0 and res == real(src, manifest, model, hp if present else None),
         f"{label}：{model}、agnos_tici.json {'有' if present else '沒有'} → 和實際執行 restore_partitions 結果相同（{kind}）")
  rc, kind, _, _ = run(src_path, manifest, "comma mici", root)
  ok(kind == "OVERRIDE", f"{label}：mici 是 OVERRIDE")
  rc, kind, _, _ = run(src_path, manifest, "comma tizi", root)
  ok(kind == "PLAIN", f"{label}：tizi 是 PLAIN")

plain = [entry(n, h) for n, h in zip(["xbl", "xbl_config", "abl", "aop", "devcfg", "boot", "system"], "0123456")]
tici = [entry("abl", "8"), entry("boot", "9"), entry("system", "7")]  # system 不在名單裡，不能被換
mp = w("agnos.json", plain); tp = w("agnos_tici.json", tici)
sp = w("like.py", DPLCC_LIKE)
differential(sp, mp, tp, "dplcc 寫法")
w("r2" + HIDDEN[len("/data/openpilot"):], tici)
rc, kind, res, _ = run(sp, mp, "comma mici", os.path.join(td, "r2"))
ok(res is not None and [p["hash_raw"][0] for p in res] == list("0183496"), "只換 abl/boot，system 不換")

# 沒有改寫的 agnos.py → PLAIN，內容不變
pp = w("plain.py", "import json\ndef flash_agnos_update(p, s, c, standalone=False):\n  update = json.load(open(p))\n  return update\n")
rc, kind, res, _ = run(pp, mp, "comma mici", td)
ok(rc == 0 and kind == "PLAIN" and res == plain, "沒有改寫的 agnos.py → PLAIN")

mutations = {
  "機型判斷改成 in": DPLCC_LIKE.replace("[-1] == 'tizi'", "[-1] in 'tizi'"),
  "多呼叫 os.system": DPLCC_LIKE.replace("  partitions_to_keep = {}\n", "  partitions_to_keep = {}\n  os.system('true')\n"),
  "名單多了 system": DPLCC_LIKE.replace("{'abl', 'boot'}", "{'abl', 'boot', 'system'}"),
  "隱藏路徑在 /data/openpilot 外": DPLCC_LIKE.replace("L2RhdGEvb3BlbnBpbG90L3N5c3RlbS9oYXJkd2FyZS90aWNpL2Fnbm9zX3RpY2kuanNvbg==",
                                                 base64.b64encode(b"/data/media/agnos_tici.json").decode()),
  "最後不是依名稱換": DPLCC_LIKE.replace("return [partitions_to_keep.get(p.get('name'), p) for p in partitions]", "return list(partitions_to_keep.values())"),
  "別的函式也藏 base64": DPLCC_LIKE + "\ndef other():\n  return base64.b64decode('L2RhdGEveC5qc29u')\n",
  "flash 裡用別的方式換": DPLCC_LIKE.replace("  update = restore_partitions(update)\n  return update", "  update = json.loads('[]')\n  return update"),
  "tizi 時回傳別的": DPLCC_LIKE.replace("      return partitions\n  partition_name_to_use", "      return []\n  partition_name_to_use"),
  "base64 變數被改兩次": DPLCC_LIKE.replace("    agnos_tici_path = base64", "    encoded_path = encoded_path\n    agnos_tici_path = base64"),
}
for name, src in mutations.items():
  rc, kind, _, out = run(w(f"m{abs(hash(name))}.py", src), mp, "comma mici", td)
  ok(rc == 5 and "UNKNOWN " in out, f"寫法改掉一點（{name}）→ 不認得（結束碼 5）")

# v0.32：dp1.0 @08edf7c 起的寫法：只有 tici 換；讀不到清單或缺項目就不刷（結束碼 2），不能當成 PLAIN
_ns = {"__name__": "c4i_check"}
exec(compile(open(CHECK, encoding="utf-8").read(), CHECK, "exec"), _ns)
STRICT = "import json, base64\ndef flash_agnos_update(p, s, c, standalone=False):\n  update = json.load(open(p))\n  update = restore_partitions(update)\n  return update\n" \
  + _ns["_STRICT_TICI"].replace("@PATH@", base64.b64encode(HIDDEN.encode()).decode())
sp2 = w("strict.py", STRICT)
for model, want, k in (("comma tici", "0183496", "OVERRIDE"), ("comma tizi", "0123456", "PLAIN"), ("comma mici", "0123456", "PLAIN")):
  rc, kind, res, out = run(sp2, mp, model, os.path.join(td, "r2"))
  ok(rc == 0 and kind == k and "STRICT 1" in out and [p["hash_raw"][0] for p in res] == list(want), f"dp1.0 新寫法：{model} → {k}")
rc, kind, _, _ = run(sp2, mp, "comma tici", os.path.join(td, "nope"))
ok(rc == 2, "dp1.0 新寫法：tici 沒有清單 → 停止")
w("r3" + HIDDEN[len("/data/openpilot"):], [entry("abl", "8")])
rc, kind, _, _ = run(sp2, mp, "comma tici", os.path.join(td, "r3"))
ok(rc == 2, "dp1.0 新寫法：tici 清單缺 boot → 停止")
for name, src in {"機型字串改掉": STRICT.replace("'tici' not in", "'tizi' not in"), "不丟例外": STRICT.replace("    raise RuntimeError(f\"{agnos", "    print(f\"{agnos"),
                  "名單多了 system": STRICT.replace("{'abl', 'boot'}", "{'abl', 'boot', 'system'}")}.items():
  rc, _, _, _ = run(w("sm.py", src), mp, "comma tici", os.path.join(td, "r2"))
  ok(src != STRICT and rc == 5, f"dp1.0 新寫法改掉一點（{name}）→ 不認得")

if len(sys.argv) >= 5:
  differential(sys.argv[2], sys.argv[3], sys.argv[4], "真的 dplcc agnos.py")

print(f"\ntest_effective：全部通過 {passed} 項")
