#!/usr/bin/env bash
# c4i install.sh v1 — 下載要安裝的 openpilot / fork 到暫存目錄（設計文件 v0.2 第 9.2 節）。
# 由手機 App 推送到 /data/c4i/，用 c4i_launch.sh 執行（systemd 暫時服務，不受 adbd 重啟、拔線影響；v0.4 起在 c4i.slice、上限 1024M）：
#   /data/c4i/c4i_launch.sh c4i-install 1024M -p Nice=10 -p IOSchedulingClass=idle -- /bin/bash /data/c4i/install.sh /data/c4i/job.env
# job.env 定義：URL BRANCH EXPECT_SHA USE_PROXY PROXY_PORT
# 這支腳本只動 /data/c4i/stage，不碰目前的 /data/openpilot；切換由 switch.sh 做。
set -uo pipefail
ENV_FILE="${1:?用法：install.sh job.env}"
# shellcheck disable=SC1090
source "$ENV_FILE"
: "${URL:?}" "${BRANCH:?}" "${EXPECT_SHA:=}" "${USE_PROXY:=0}" "${PROXY_PORT:=18080}"
HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
source "$HERE/common.sh"

STAGE_DIR=$C4I/stage
STAGE=$STAGE_DIR/openpilot
LOG=$C4I/install.log
STATE=$C4I/state
state() { write_state "$STATE" "$@"; echo "[$(date -u +%FT%TZ)] STATE $*"; }
fail()  { state "FAILED $1 $2"; echo "FAILED: $2"; exit 1; }

c4i_set_proxy "$USE_PROXY" "$PROXY_PORT"
export GIT_LFS_SKIP_SMUDGE=1
g() { as_user env GIT_LFS_SKIP_SMUDGE=1 GIT_TERMINAL_PROMPT=0 "$@"; }

exec >>"$LOG" 2>&1
echo "==== c4i install $(date -u +%FT%TZ) url=$URL branch=$BRANCH expect=${EXPECT_SHA:-（不指定）} proxy=$USE_PROXY"

state "PREPARE 0 清理暫存"
rm -rf "$STAGE_DIR" && mkdir -p "$STAGE_DIR" || fail PREPARE "無法建立暫存目錄"
[ -n "$C4I_RUN_AS" ] && { chown "$C4I_RUN_AS:$C4I_RUN_AS" "$STAGE_DIR" || fail PREPARE "無法設定暫存目錄擁有者"; }

if [ "$USE_PROXY" = 1 ]; then
  state "PREPARE 0 檢查經手機上網"
  code=$(as_user curl -sS -o /dev/null -w '%{http_code}' --max-time 20 https://github.com 2>&1) || code="錯誤：$code"
  echo "經手機連 github.com：$code"
  case "$code" in
    [1-5][0-9][0-9]) ;;
    *"not yet valid"*|*"has expired"*|*"(60)"*) fail CLOCK "裝置時間不對（現在是 $(date -u +%F)），HTTPS 憑證檢查失敗";;
    *) fail PROXY "裝置無法經手機上網（$code）";;
  esac
fi

# v0.18：時鐘錯誤造成的憑證失敗另外標成 CLOCK（不是網路問題）
clock_bad() { tail -n 40 "$LOG" | grep -qiE 'certificate (is not yet valid|has expired)'; }
state "FETCH 0 下載中"
g git clone --progress "$URL" -b "$BRANCH" --depth=1 --recurse-submodules "$STAGE" || { clock_bad && fail CLOCK "裝置時間不對（現在是 $(date -u +%F)），HTTPS 憑證檢查失敗"; fail FETCH "git clone 失敗"; }

cd "$STAGE" || fail FETCH "找不到暫存目錄"
state "CHECKOUT 80 切換到指定版本"
g git checkout "$BRANCH"                || fail CHECKOUT "checkout 失敗"
g git reset --hard "origin/$BRANCH"     || fail CHECKOUT "reset 失敗"
state "SUBMODULE 82 子模組"
g git submodule update --init --recursive || fail SUBMODULE "submodule 失敗"

if [ -n "$(g git ls-files ':(attr:filter=lfs)' | head -1)" ]; then
  state "LFS 85 下載大型檔案"
  if [ -f tools/lfs.sh ]; then g ./tools/lfs.sh pull; else g git lfs pull; fi || fail LFS "LFS 下載失敗"
fi

state "VERIFY 95 驗證"
[ -x launch_openpilot.sh ] || fail VERIFY "缺少 launch_openpilot.sh"
HEAD_SHA=$(g git rev-parse HEAD)
echo "HEAD=$HEAD_SHA"
[ -z "$EXPECT_SHA" ] || [ "$HEAD_SHA" = "$EXPECT_SHA" ] || fail VERIFY "commit 不符（$HEAD_SHA ≠ $EXPECT_SHA）"
if g git submodule status --recursive | grep -q '^[-+U]'; then fail VERIFY "submodule 不完整"; fi
# 還是 LFS 指標檔（沒下載到內容）的檔案
lfs_left=0
while IFS= read -r -d '' f; do
  [ -f "$f" ] || continue
  if head -c 100 "$f" | grep -q '^version https://git-lfs.github.com/spec/v1'; then lfs_left=$((lfs_left + 1)); echo "LFS 未下載：$f"; fi
done < <(g git ls-files -z ':(attr:filter=lfs)')
[ "$lfs_left" = 0 ] || fail VERIFY "還有 $lfs_left 個 LFS 檔沒下載"
if [ -n "$C4I_RUN_AS" ]; then
  [ -z "$(find "$STAGE" ! -user "$C4I_RUN_AS" -print -quit)" ] || fail VERIFY "有檔案不是 $C4I_RUN_AS 擁有"
fi
AGNOS_TARGET=$(sed -n 's/.*AGNOS_VERSION="\([^"]*\)".*/\1/p' launch_env.sh 2>/dev/null | head -1)
echo "AGNOS_VERSION（fork 需要）=$AGNOS_TARGET；目前=$(cat "$C4I_VERSION_FILE" 2>/dev/null)"
printf 'HEAD=%s\nAGNOS_TARGET=%s\nPREBUILT=%s\n' "$HEAD_SHA" "$AGNOS_TARGET" "$([ -f prebuilt ] && echo 1 || echo 0)" > "$C4I/stage.info"
state "READY 100 下載完成，等待切換"
