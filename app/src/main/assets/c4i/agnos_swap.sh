#!/usr/bin/env bash
# c4i agnos_swap.sh v2（在 /data/openpilot 目錄、以 PYTHONPATH 執行） — 只給「強制重刷 AGNOS（版本相同也重刷）」用（設計文件 v0.2 第 9.3、15.4 節）。
# 版本相同時開機腳本不會自己切槽，所以在使用者於 App「第二次確認」之後，才執行這支：
#   以 comma 身分跑 /data/openpilot 自己的 agnos.py --verify <manifest>：
#   另一個槽驗證通過才切槽（agnos.py 內部呼叫 abctl --set_active），不通過就什麼都不改。
# 不會重開機。
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
source "$HERE/common.sh"
OP=$C4I_DATA/openpilot
LOG=$C4I/agnos.log
STATE=$C4I/agnos.state
state() { write_state "$STATE" "$1 ${2:-}"; echo "[$(date -u +%FT%TZ)] STATE $1 ${2:-}" >> "$LOG"; }
fail()  { state FAILED "$1"; exit 1; }

read -r cur _ < "$STATE" 2>/dev/null || cur=""
[ "$cur" = AGNOS_READY ] || fail "AGNOS 狀態不是 AGNOS_READY（目前：${cur:-無}），不切槽"
LC="$OP/launch_chffrplus.sh"
[ -f "$LC" ] || fail "找不到 $LC"
AGNOS_PY=$(sed -n 's/^[[:space:]]*AGNOS_PY="\$DIR\/\(.*\)"[[:space:]]*$/\1/p' "$LC" | head -1)
MANIFEST=$(sed -n 's/^[[:space:]]*MANIFEST="\$DIR\/\(.*\)"[[:space:]]*$/\1/p' "$LC" | head -1)
[ -n "$AGNOS_PY" ] || AGNOS_PY=openpilot/common/hardware/comma/agnos.py
[ -n "$MANIFEST" ] || MANIFEST=openpilot/system/hardware/comma/agnos.json
AGNOS_PY="$OP/$AGNOS_PY"; MANIFEST=$(readlink -f "$OP/$MANIFEST")
[ -f "$AGNOS_PY" ] && [ -f "$MANIFEST" ] || fail "找不到 agnos.py 或 manifest"
state AGNOS_SWAP
if as_user_in "$OP" python3 "$AGNOS_PY" --verify "$MANIFEST" >> "$LOG" 2>&1; then
  state AGNOS_SWAPPED "下次開機使用另一個槽"
else
  fail "另一個槽驗證不通過，沒有切槽"
fi
