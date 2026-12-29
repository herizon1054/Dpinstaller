# DP安裝器 v0.32

- **C3 裝 dp1.0 新版（agnos.py 只讓 tici 換 abl/boot、讀不到 agnos_tici.json 就停止）時 AGNOS 刷不了**：
  v0.31 認不得這個寫法，C3 會「刷寫失敗 3 次」或「刷完驗證不通過」；C3X / C4 升級正常，但降版會被擋（BLOCKED）。
  現在認得，並改用 `c4i_agnos_check.py flash` 照算好的實際 manifest 刷，不讀目前的 /data/openpilot。舊寫法的流程沒變。
- **英文介面的「降版」「清除舊系統槽」一定失敗**：送到裝置的確認文字被翻成英文，腳本只認中文。現在固定送中文。

改的檔案：c4i_agnos_check.py、c4i_agnos_flash.sh、InstallJob.kt、test_effective.py、版本號 0.32。
測試：265 項 × 2、test_effective 27 項通過；還沒在實機測過。


# OpenPilot安裝器 v0.27（tw.c4tools.installer）

## v0.27 改了什麼

- **安裝前先檢查 C4 自己有沒有連網**：在「安裝前確認」頁加了一張網路狀態卡。開始安裝前會確認 C4 本身連得到外網（對 github.com 做唯讀連線測試），連不上就把「開始安裝」鎖住。
- **下載一律走 C4 自己的 Wi-Fi**：不再用手機 USB 反向分享下載。C4 沒連網時卡片會提示「請先讓 C4 連上 Wi-Fi（可連手機熱點），下載走 C4 的 Wi-Fi，不要用手機 USB 分享」，連上後按「重新檢查網路」即時更新狀態、通過才放行。
- 「選擇軟體」頁原本的「網路來源」切換（自動／C4／經手機）拿掉，改成一句說明；確認頁的「網路」說明與安裝前檢查 P8 也一起改成這個規則。

改的檔案：MainActivity.kt、Preflight.kt（版本號 0.27）。測試 265 項 × 2 通過。


## v0.26 改了什麼

- **「備份與還原」「清除舊系統槽」改整行**：裝置資訊頁這兩張卡不再並排兩欄，改成上下各佔整行（像「查看安裝進度」「選擇要安裝的軟體」那樣），標題完整顯示、不再截斷成「清除舊系...」、也不用縮字。
- **「離開程式」按鈕的 X 圖標置中**：圖標改成填滿圓圈置中，和文字在同一行一起對齊。
- **安裝進度頁「請保持 App 在前景，不要拔 USB 線」改置中**：原本靠左、換行後看起來散，改成置中。
- **安裝進度頁字體縮小**：步驟清單（準備、下載、切到指定版本…）、「執行狀況」區塊內的文字（下載百分比、AGNOS 訊息等）都縮小一級。
- **「日誌」區塊高度改成跟「執行狀況」一樣**：兩塊都是 170dp，不再一高一低。

改的檔案：Ui.kt、MainActivity.kt（版本號 0.26）。測試 265 項 × 2 通過。


## v0.25 改了什麼

- **統一卡片風格**：所有方塊和橫向按鈕一律「圖標固定在前（左）、文字置中」，各卡片圖文對齊一致。半寬卡（備份與還原、清除舊系統槽）即使文字換行，圖標也不再位移、不再跑版。
- **說明文字排版**：全畫面多行說明統一行距；勾選項（強制重刷、adbwatch 等）字級和內文一致、方塊對齊第一行、換行整齊。
- **字體縮小**：
  - 主畫面「檢查結果」區塊內文（型號、AGNOS、/data、行駛狀態、目前安裝）縮小。
  - 「查看日誌」頁的日誌文字縮小。
  - 「備份與還原」「清除舊系統槽」兩張半寬卡的標題縮小到不換行。

改的檔案：Ui.kt、MainActivity.kt（另外版本號 0.25）。測試 265 項 × 2 通過。


## v0.24 改了什麼

- **按鈕內容置中**：方塊和橫向按鈕裡的圖標＋文字改成垂直水平置中。
- **圖標圓圈放大**：圓框加大、圖標加內距，不會貼到框。
- **按下反白**：所有可按的按鈕（方塊、膠囊、橫列、一般按鈕）加上按下時的反白回饋（ripple）。
- **按鈕等高**：首頁「說明」「儲存報告」高度和「接上 OP」卡一致（所有方塊按鈕最低 64dp、等高）。
- **離開程式靠底部**：首頁用中間留白把「離開程式」頂到畫面底部，底下保留導覽列的間距（ScrollView fillViewport ＋ 系統列 inset），不緊貼系統導覽列。

改的檔案：Ui.kt、MainActivity.kt（另外版本號 0.24）。測試 265 項 × 2 通過。


## v0.23 改了什麼

- **全面縮小版面**：所有畫面字級和內距調小一級（標題 28→22、內文 15→14、卡片字 20→17、按鈕 16→15、標籤縮小），讓每頁明顯變短。
- **方塊按鈕改橫向**：圖標縮小、和文字並排在同一行（不再圖標在上文字在下），高度大幅下降。主畫面和裝置資訊頁都能一屏看完、不用下滑。
- **離開程式**橫列也跟著縮小。
- **改名**：「清除舊槽」全部改成「清除舊系統槽」（主畫面按鈕、清除頁標題、其他畫面）。

改的檔案：Ui.kt、MainActivity.kt（另外版本號 0.23）。測試 265 項 × 2 通過。


## v0.22 改了什麼

- **離開程式**：留在首頁最下方，改成一整行的按鈕（高度更矮、長度拉滿整行），圖標和文字並排在同一行（不再是圖標在上文字在下）。進行中擋下的邏輯保留：刷寫、切換、還原、清槽中會擋下，下載中會先問。
- 首頁一頁放完，不用下滑。其餘同 v0.21。

改的檔案：Ui.kt、MainActivity.kt（另外版本號 0.22）。測試 265 項 × 2 通過。


## v0.21 改了什麼

- **離開程式**：從那排方塊裡拿出來，放到首頁最下方獨立一列，寬度維持（跟一排三個時一樣），高度縮小。說明、儲存報告留在上面一排。
- **版權**：作者 herizon1054。關於頁顯示「作者：herizon1054」，版權寫「© 2026 herizon1054」。
- **R8 混淆**：release 打開 `isMinifyEnabled` 和 `isShrinkResources`，規則在 `app/proguard-rules.pro`。
  - 保留：ADB（adb/usb）、C4 工作邏輯（c4，含用字串還原的 enum）、JSON（net）、MainActivity，以及當機堆疊的行號。
  - 這個 App 沒有第三方依賴、沒有反射或 JNI，所以 R8 預設其實就安全；keep 規則是保守做法，避免混淆後連不上 C4 或腳本壞掉。
  - 注意：R8 只在 Android Studio 的 release build 跑，這邊的假裝置測試（265 × 2）驗證的是邏輯，不是混淆後的 APK。請在 Android Studio 出 release 後，在手機上實測一次連線與刷寫流程。

改的檔案：Ui.kt、MainActivity.kt、app/build.gradle.kts、app/proguard-rules.pro（新增，另外版本號 0.21）。


## v0.20 改了什麼

- **方塊按鈕圖標**：每個圖標加圓形外框（不會看成文字），放在文字下方。首頁和裝置資訊頁都套用。
- **儲存報告**：圖標改成文件圖案（折角紙＋三行字）。「選擇要安裝的軟體」圖標改成 ↓，跟報告分開。
- **離開程式**：首頁新增「✕ 離開程式」，首頁按返回鍵也一樣。
  - AGNOS 刷寫、切換、還原、清除舊槽進行中 → 擋下，顯示「完成前請不要離開程式」。
  - 下載安裝中 → 問一下再離開（裝置上的下載會繼續跑，重新連線可看進度）。
- **首頁一屏放完**：介紹文字移到右上「關於」，裡面有版本、介紹和版權；說明／儲存報告／離開程式一排三個；上次安裝縮成一行。
- **版權**：目前是佔位文字「© 2026 〔版權名稱待填〕 版權所有」，在 MainActivity.kt 的 COPYRIGHT。

改的檔案：Ui.kt、MainActivity.kt（另外版本號 0.20）。測試 265 項 × 2 種 adbd 通過。


## v0.19 改了什麼

**第一次開機編譯提示**（只對沒有 prebuilt 的分支；有 prebuilt 的不顯示）：

- 等待切換、切換中、「重開」按鈕旁、按下重開後的畫面都顯示：「重開機後第一次開機要編譯，可能需要較長時間…編譯完成前請勿重開機或拔電」。
- 切換步驟多一行「開機後編譯」。
- 「重開機後驗證」看到 build.py 或 scons 在跑、manager 還沒起來 → 顯示「編譯中，請稍候」，每 10 秒自動更新，不會逾時判失敗；編譯中不把分支名稱當成不符。
- 修正：manager/build 偵測原本會比對到執行檢查指令的 shell 自己，可能誤報「在跑」。

**清除舊 AGNOS 槽**（10:13 實測：_a 清完又按了一次）：

- 備用槽已經是不可開機 → 只顯示「✓ _a 已清除（不可開機），不用再清」，沒有按鈕。之後刷進新 AGNOS 並切過去，按鈕才會再出現。
- 裝置端也一樣：已經不可開機又沒勾寫 0，就不再動 GPT，回報「沒有變更」。

**新版面**（Merlin：版型參考 opview，顏色以白底／淡灰底為主；按鈕要在第一屏）：

- 淡灰頁面、白色圓角卡片、膠囊按鈕、外框狀態標籤、左上大標題＋右上膠囊（說明／返回／重新檢查／日誌）。
- 確認類按鈕（開始安裝、降版、切換、重開、還原、清除）維持暗紅底 #800E13，字改白色粗體（暗紅底上黑字看不清楚）。
- 首頁：連線卡片（已連線／未連線標籤＋連線步驟）、方塊按鈕「接上」「說明」「儲存報告」。
- 裝置資訊：方塊按鈕在最上面（重開機後驗證、安裝進度、選擇軟體、備份與還原、清除舊槽），檢查結果收進卡片，標籤顯示「全部正常／N 個提醒／N 項要處理」。
- 安裝前確認：版本卡片、AGNOS 卡片（同意勾選）、「開始安裝」緊接在後；補充說明和其他選項放按鈕下面。
- 安裝進度：動作卡片（警語＋降版／切換／重開／重試）在步驟清單正下方，執行狀況、日誌框在下面；輪到使用者時自動捲到按鈕，執行狀況多一行「▲ 下一步：按上方按鈕」。
- 連線失敗、連線中斷：按鈕在上，連線步驟在下。
- 清除舊槽：警告＋勾選＋「清除 _x」在上，「會做什麼」在下。
- 選擇軟體、分支、備份與還原、重開機後驗證、日誌：改成卡片＋右上「返回」。

改的檔案：MainActivity.kt、Ui.kt、InstallJob.kt、assets/c4i/c4i_slot_clear.sh（另外版本號 0.19）。測試 265 項 × 2 種 adbd 通過。

# v0.18

## v0.18 改了什麼

首頁、看不到裝置、連線失敗、連線中斷、說明頁都顯示同一份連線步驟（Merlin 實測的流程）：

1. 裝置開機後接上手機
2. 裝置設定 → 開發人員 → 打開 ADB（已開就關掉再打開）
3. 裝置設定 → 裝置 → 重開機
4. 開好後按「接上」或「重新連線」

手機「USB 控制方」要選「這部裝置」的提示保留。

**時間自動校正**（09:52 實測：重開機後裝置時鐘落後，HTTPS 憑證被判「還沒生效」，被誤報成「無法經手機上網」）：

- 手機一連上，裝置時間和手機差超過 10 分鐘就自動改成手機時間，寫進日誌。原本的校正按鈕和確認框拿掉。
- 行駛中（onroad）不校正，停車後重新連線才改。offroad 時校正，openpilot 可能自己重啟一次，不影響。
- 開始下載、開始刷 AGNOS 前再檢查一次。
- 憑證時間錯誤改標成「裝置時間不對」（CLOCK），按重試會先校正再下載。

改的檔案：MainActivity.kt、InstallJob.kt、Preflight.kt、assets/c4i/install.sh（另外版本號 0.18）。測試 260 項 × 2 種 adbd 通過。

# v0.17

## v0.17 改了什麼

- App 名稱「C4 安裝器」改成 **OpenPilot安裝器**（桌面圖示下的名字、首頁標題、報告標題）。
- 套件名 `tw.c4tools.installer`、報告資料夾 `Download/C4Installer`、報告檔名都沒改，直接覆蓋安裝即可，原本的設定和報告都在。
- 改的檔案：strings.xml、MainActivity.kt（另外版本號 0.17）。

# v0.16（tw.c4tools.installer）

## v0.16 改了什麼

- **分支清單依更新日期排序**（新→舊），每個分支後面列出最後更新日期（例如 `update　2026-12-15`）。
  - 一次請求查完所有分支（git 協定，只拿每個分支最新那一個 commit，不下載檔案），實測 commaai/openpilot 230 個分支約 0.2 秒。
  - 查不到日期時照舊依名稱排序，不影響安裝。
- **報告**：清除舊槽的紀錄如果比之後的 AGNOS 刷寫舊，會註明「之後又刷過 AGNOS，以槽狀態為準」；已切換且重開過會標「之後已重開機」。
- 改的檔案：ForkResolver.kt、MainActivity.kt、InstallJob.kt（另外版本號 0.16）。測試 254 項 × 2 種 adbd 通過。


## v0.15 改了什麼

「備份與還原」每份備份改成這樣顯示：

- **Candy0707/openpilot · update**（粗體：fork · 分支）
- @7c54342 · 2026-12-15 · AGNOS 20.8 · 備份於 12/15 02:09
- openpilot-20261214T180911Z（原本的資料夾名，小字）

- 資訊是安裝前檢查時直接讀每份備份資料夾的 git，舊備份也看得到，不用重做。
- 「還原時換下」= 還原時被換下來的版本；讀不到 git 的會寫「讀不到 git 資訊」。
- 還原、刪除、清除全部的確認框也改用這個名稱。
- 改的檔案：preflight.sh、Preflight.kt、MainActivity.kt（另外版本號 0.15）。測試 248 項 × 2 種 adbd 通過。


## v0.14 改了什麼（2026-12-15 03:41 報告）

實測：刷 AGNOS 19.8.1 到備用槽途中按了「還原」又重開機，刷寫被中斷，重開後畫面一直停在「刷寫中 try=2」。

- AGNOS 刷寫中不能還原、不能重開機：按鈕變灰並顯示原因；C4 上的腳本也會擋（還原 rc=5、狀態不變）。
- AGNOS 刷寫中切換也會被 C4 擋下，狀態維持「下載完成」。
- 刷寫被中斷（重開機、斷電）會直接顯示：資訊頁和進度頁都會寫出備用槽是半成品、不能開機，目前的槽正常；有同意時可以按「重試」。
- 報告一律附上最後讀到的 agnos.log 結尾（拔線後存報告也有）；狀態和 AGNOS 狀態每次改變都記進日誌。
- 重開機按鈕：C4 拒絕時不會誤顯示「正在重開機」。
- 假環境測試 243 項 × 兩種 adbd 全部通過。


## v0.13 改了什麼

- 安裝中畫面：「執行狀況」和「日誌」各放一個固定高度的框，可以各自上下滑動，不會把整頁拉長。
- 有新內容會自動捲到最下面；往上滑看舊內容時不會被拉回去，滑回最底就恢復自動跟隨。
- 日誌框顯示最後 40 行（原本 8 行），AGNOS 刷寫紀錄顯示最後 15 行（原本 6 行）。
- 其他流程沒變。假環境測試 231 項 × 兩種 adbd 全部通過。


## v0.12 改了什麼（Merlin 2026-12-15 03:00 要求與實測）

### 1. 切換過程逐步顯示
- 「下載完成，等待切換」和「切換中」畫面列出步驟，切換中即時打勾：
  停止 openpilot → 備份目前版本 → 換上新版 → 寫入開機腳本（continue.sh）→ 寫入磁碟 → 重開機
  （有刷 AGNOS 時，重開機那行會註明「開機時切到 AGNOS x，會多重開一次」）。
- `switch.sh` v2 依步驟寫狀態：`SWITCH 10/35/60/80/95` → `SWITCHED 100`，App 用百分比對應步驟。

### 2. 固定警告與 Offroad 檢查
- 等待切換、切換中都用紅色粗體顯示「請不要拔除電源，車輛熄火並且處於 Offroad」。
- 進度輪詢多讀 `IsOnroad`、`IsOffroad`：onroad，或 IsOffroad 不是 1 → 切換按鈕變灰並寫出原因；
  讀不到 IsOffroad（openpilot 沒在跑）時不擋，提醒自己確認已熄火。
- C4 端 `switch.sh` 再檢查一次；擋下時狀態維持「下載完成」（READY，附「未切換：原因」），熄火後可以直接再按切換，
  不再變成「失敗」。暫存目錄不完整才算失敗（`SWITCHCHECK`，什麼都沒改，可重新下載）。

### 3. 修正：按「切換」顯示「切換失敗」，其實成功（v0.10 實測，2026-12-15 03:00）
- 原因：切換按鈕送出兩次（03:00:18.9 和 03:00:19.9）。第一次成功；第二次被 systemd 拒絕
  （Unit c4i-switch.service was already loaded），App 把它顯示成失敗。按下後畫面沒有馬上變化，很容易再按一次。
- 修法：
  - 按下「切換」後按鈕立刻變灰、顯示「切換啟動中…」，15 秒內不能再按。
  - `startSwitch` 先在 C4 上確認狀態還是 READY、c4i-switch 沒在跑，才寫 switch.env 和啟動；否則回傳 false，
    日誌記「切換已經開始或已經完成，不重複啟動」，不跳失敗視窗。
  - `switch.sh` 看到狀態不是 READY 就直接結束，**不改狀態檔**（v0.11 以前會把「已切換」改寫成「失敗」）。
  - 啟動指令沒收到回應（例如 USB 斷線）時不跳「切換失敗」，記一行並以 C4 上的狀態為準。

### 4. 其他按鈕也不會送兩次
- 所有按鈕：同一顆 1.5 秒內只算一次，按下後暫時變灰。
- 開始安裝／重試：啟動中再按不會再啟動。
- 還原、切到剛刷好的 AGNOS 槽、裝置檢查、清除舊槽：C4 上同一個工作已經在跑 → 不再啟動、不覆寫它的設定檔，
  日誌記「已經在進行中，不重複啟動」，不跳失敗。
- `restore.sh` v2：同一份備份剛還原過（狀態是還原中／已還原）再送一次 → 直接結束，不改狀態。
- 刷 AGNOS 在 v0.10 已經有同樣的保護。

### 5. 降版說明縮短（Merlin：太囉嗦）
- 確認頁：一行「需要 AGNOS x，比目前 y 舊，預設不安裝」，風險只剩三行：
  只寫備用槽、目前的不動／開不了機自動退回，硬體異常要自己切回／最壞用 flash.comma.ai 重刷。
- 裝置檢查結果一行，例如「✓ 通過：boot 認得這台（comma mici）；fork 改用 agnos_tici.json，abl 無法檢查」。
- 降版按鈕上方只留同樣的三行。

### 換了哪些檔（和 v0.11 比）

- `app/build.gradle.kts`（versionCode 12、versionName 0.12）
- `app/src/main/assets/c4i/switch.sh`
- `app/src/main/assets/c4i/restore.sh`
- `app/src/main/java/tw/c4tools/installer/c4/InstallJob.kt`
- `app/src/main/java/tw/c4tools/installer/ui/MainActivity.kt`
- `app/src/main/java/tw/c4tools/installer/ui/Ui.kt`
- `app/src/main/java/tw/c4tools/installer/net/ForkResolver.kt`（只改 User-Agent 版本）
- `tools/verify/VerifyInstaller.kt`
- `README.md`

### 測試

模擬 C4 測試 231 項 × 兩種 adbd 全部通過（新增 18 項：onroad／IsOffroad=0 擋下後仍是 READY、逐步狀態、
切換和還原重複送出不改狀態、裝置檢查／還原／切槽已在跑時不再啟動）；`test_effective.py` 19 項通過。

---


## v0.11 改了什麼（Merlin 2026-12-15 要求）

1. **頁面依機型改名**：讀 `/sys/firmware/devicetree/base/model`，畫面上的裝置名稱顯示 `C3 TICI`、`C3X TIZI`、`C4 MICI`；
   都不符或還沒連線時顯示 `OP`。分支提醒、報告標題也用同樣的名字。App 名稱「C4 安裝器」是安裝時固定的，不會跟著變。
2. **圖示改圓形**：自適應圖示背景改成透明，前景自己畫暗紅（#800E13）圓、白色 logo 在圓裡。
   不管啟動器的遮罩是方形、圓角方形還是圓形，看到的都是圓。主題圖示（Android 13+）用新的 `ic_launcher_monochrome`（只有白色 logo）。
3. **需要確認的按鈕改紅底黑字粗體**：開始安裝、取消、重試、刷 AGNOS、降版、切換、第二次確認切槽、時間校正、還原、刪除備份、清除舊槽、重開機。
4. **說明縮短**：首頁、說明頁、確認頁、降版警告、切換說明等都改成短句。
5. **完整 LOG**：按鈕放上面、日誌在下面，打開就自動捲到最下面。
6. **修正安裝一開始短暫跳出別的狀態**：原因是按下開始後，每 2 秒的進度讀取可能排在「推腳本、啟動服務」之前，
   讀到上一次留下的狀態（例如「已切換」）或刪掉後的空狀態，下一次讀取才變回安裝中。
   修法：啟動期間不讀進度；C4 端啟動服務後立刻寫初始狀態（安裝 = `PREPARE 0 啟動中`、刷 AGNOS = `AGNOS_PREPARE`），
   用 `mv -n` 寫，腳本自己已寫的狀態不會被蓋掉。
7. **進度頁提示**：不再顯示可以離開畫面，固定顯示「請保持 App 在前景，不要拔 USB 線」。

### 換了哪些檔（和 v0.10 比）

- `app/build.gradle.kts`（versionCode 11、versionName 0.11）
- `app/src/main/java/tw/c4tools/installer/c4/DeviceModel.kt`
- `app/src/main/java/tw/c4tools/installer/c4/InstallJob.kt`
- `app/src/main/java/tw/c4tools/installer/net/ForkResolver.kt`（只改 User-Agent 版本）
- `app/src/main/java/tw/c4tools/installer/ui/Ui.kt`
- `app/src/main/java/tw/c4tools/installer/ui/MainActivity.kt`
- `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml`
- `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_foreground.png`（換圖）
- `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_monochrome.png`（新增）
- `tools/verify/VerifyInstaller.kt`（新增 4 項檢查：啟動後立刻讀到這次的狀態、AGNOS 啟動後立刻有狀態；分支提醒改用新名稱）
- `README.md`

圖示換了之後，手機桌面可能要把 App 移除再裝一次才會更新（啟動器會快取圖示）。

### 測試

模擬 C4 測試 213 項 × 兩種 adbd（AGNOS 20.8 的 256 KB、AGNOS 18.4 的 4096＋checksum）全部通過；`test_effective.py` 19 項通過。

---


## v0.10 改了什麼

### 1. 刷 AGNOS 一律暫停 openpilot（Merlin 要求）

- 拿掉「AGNOS 刷寫期間暫停 openpilot」勾選框（確認頁、下載後才要刷、重試、降版這四個地方）。
  原本的位置改成一行說明：刷 AGNOS 時會自動暫停 openpilot，畫面會暫時關掉；刷完或失敗都會自動恢復。
- 升級、降版、強制重刷都一樣：刷寫前 `systemctl stop comma`，腳本結束（成功或失敗）一定 `systemctl start comma`。
- `c4i_agnos_flash.sh` v7：`PAUSE_OPENPILOT` 預設改成 1，App 也一律送 1。
- 暫停之後裝置可用記憶體仍低於 700 MB 時，訊息改成「已暫停 openpilot，裝置可用記憶體仍只有 N MB…沒有寫任何分割區；可以重開機後再試」（不再叫你去勾選）。
- 報告的 AGNOS 同意那行改成 `暫停openpilot=一律`。

### 2. 修正：按「降版」後顯示「降版失敗」，其實正在刷（v0.9 實測，2026-12-15 02:01）

- 原因：按「降版 18.4」時，按鈕自己啟動一次刷寫，背景每 2 秒的自動前進（autoAdvance）也看到同意而再啟動一次，
  兩次相隔 0.08 秒。第一次成功在刷；第二次被 systemd 拒絕（Unit c4i-agnos.service was already loaded），App 把它顯示成失敗。
  第二次還先刪了 agnos.state、重送了一樣內容的 agnos.env，刷寫本身不受影響。
- 修法：
  - 自動開始只用在「確認頁同意、下載完自動刷」；降版、下載後才發現要刷、重試這三個按鈕自己啟動，不再經過自動開始。
  - 所有啟動都走同一個入口；`startAgnosFlash` 先問 `c4i-agnos` 是否已在跑，已在跑就不推 agnos.env、不刪 agnos.state、
    不啟動，回傳 false，日誌記「AGNOS 刷寫已經在進行中，不重複啟動」，**不跳失敗視窗**。
  - C4 端指令再檢查一次（active/activating 就 exit 9）；萬一兩個啟動真的同時到，systemd 回「already loaded」也當成已在跑。

### 換了哪些檔（和 v0.9 比）

- `app/build.gradle.kts`（versionCode 10、versionName 0.10）
- `app/src/main/java/tw/c4tools/installer/ui/MainActivity.kt`
- `app/src/main/java/tw/c4tools/installer/c4/InstallJob.kt`
- `app/src/main/java/tw/c4tools/installer/net/ForkResolver.kt`（只改 User-Agent 版本）
- `app/src/main/assets/c4i/c4i_agnos_flash.sh`、`app/src/main/assets/c4i/common.sh`
- `tools/verify/VerifyInstaller.kt`
- `README.md`

### 測試

- 假 C4 全套：211 項，兩種 adbd（256K、AGNOS 18.4 的 4096＋checksum）都全部通過。
  新增：刷寫已在跑時再啟動 → 回傳 false、不動 agnos.env / agnos.state；沒勾選也會暫停；失敗後一樣重新啟動 openpilot。
- test_effective：19 項通過。

## v0.9 改了什麼：依機型處理 comma 3 / 3X / 4（Merlin 要求）

App 連上後讀裝置樹型號 `/sys/firmware/devicetree/base/model`，取「comma 」後面的字（和 openpilot 自己的判斷一樣）：

| 型號字串 | 機型 | 畫面上的簡稱 |
|---|---|---|
| comma tici | comma 3 | C3 |
| comma tizi | comma 3X | C3X |
| comma mici | comma 4 | C4 |
| 其他、讀不到 | — | 安裝前檢查打 ✗，**停止，不能安裝** |

### 分支轉換（照 openpilot 官方安裝程式 installer.cc 的 branchMigration，2026-12 master）

| 機型 | 輸入的分支 | 實際裝的分支 |
|---|---|---|
| C3（tici） | release3、release-tici、release3-staging、nightly、nightly-dev | release-tici |
| C3（tici） | master | master-tici |
| C3X（tizi） | release3 / release3-staging | release-tizi / release-tizi-staging |
| C4（mici） | release3 / release3-staging | release-mici / release-mici-staging |

- v0.8 以前是「一律轉成 release-mici」，在 C3 / C3X 上會裝錯分支；v0.9 改成先知道機型、選好分支後才轉。
- 轉換後的分支要在那個 repo 裡真的存在才換；不存在（fork 常見）就照你選的裝，確認畫面用橘字提醒。
- 分支名稱寫明是別的機型（例如在 C3X 上選 release-mici）→ 橘字提醒，不擋（fork 的分支名稱不一定照官方慣例）。
- 分支清單把名稱寫著這台機型的分支排在最前面；預設清單改成 `commaai/release3`（會自動轉成這台的 release 分支）。已經存過的預設清單不會被改。

### AGNOS 檢查與刷寫

- 裝置檢查、dplcc 規則（tizi 不換 abl/boot，tici / mici 換成 agnos_tici.json 的版本）本來就是讀「這台」的型號，三種機型都走同一套；確認畫面和說明文字改成顯示這台的型號字串（comma tici / tizi / mici）。
- C4 端（現在是「裝置端」）腳本的錯誤訊息不再寫死「C4」。

### 畫面文字

- 連上之後，所有寫「C4」的地方改成這台的簡稱（C3 / C3X / C4）；還沒連上時顯示「comma 裝置」。
- C3 / C3X 在安裝前檢查和確認畫面會註明「還沒在這種機型實測過」。
- App 名稱還是「C4 安裝器」，沒改。

### 還沒驗證的地方（請先測這個）

- **手機 USB 主機 ADB 連 C3 / C3X：完全沒測過。** C3 / C3X 的 USB-C 平常接車上線束和 panda，能不能像 C4 一樣讓手機當主機連上 ADB 不確定。建議先用之前的測試 APK（C4 ADB 測試）接接看，看手機抓不抓得到它的 ADB。
- C3（tici）：官方安裝程式把 release3、nightly 都轉到 release-tici，表示官方主線已經不給 comma 3 用。要不要刷 AGNOS 一樣照 fork 的 launch_env.sh 判斷，App 沒有針對 C3 另外處理。

### 換了哪些檔（和 v0.8 比）

新增：`app/src/main/java/tw/c4tools/installer/c4/DeviceModel.kt`
修改：`ui/MainActivity.kt`、`c4/Preflight.kt`、`c4/InstallJob.kt`、`net/ForkResolver.kt`、`net/ReverseProxy.kt`、`ui/ReportSaver.kt`、`usb/UsbAdbTransport.kt`、`adb/AdbConnection.kt`、`app/build.gradle.kts`（0.9 / versionCode 9）、
`app/src/main/assets/c4i/`：`c4i_agnos_flash.sh`、`c4i_slot_clear.sh`、`install.sh`、`restore.sh`、`switch.sh`（只改錯誤訊息的字）、
`tools/verify/VerifyInstaller.kt`、`README.md`

### 測試

假裝置測試在兩種 adbd 模式（20.8 的 256K、18.4 的 4096 加 checksum）各 206 項全部通過（多了三種機型的安裝前檢查、認不得的型號要停止、官方分支轉換表、分支存在才轉、跨機型分支提醒）；dplcc 規則的 19 項單元測試（含 tici / tizi / mici）通過。都是電腦上的假裝置，不是真機。


## v0.8 改了什麼：加 App 圖示（Merlin 要求）

- 用 Merlin 給的 dragonpilot 方向盤龍圖：上方的「DRAGONPILOT」改成「DP INSTALLER」，底色改成暗紅（#800E13），圖案維持白色。
- 做成 Android 自適應圖示（minSdk 26 起都用這個）：
  - `res/mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml`：背景＝暗紅色、前景＝白色圖案；Android 13 起的「主題圖示」也用同一張前景。
  - `res/mipmap-mdpi … xxxhdpi/ic_launcher_foreground.png`：108dp 畫布，圖案直徑 64dp，放在 66dp 安全區內，圓形、圓角方形遮罩都不會切到字。
  - `res/values/ic_launcher_background.xml`：底色。
  - `AndroidManifest.xml`：加 `android:icon`、`android:roundIcon`。
- App 名稱還是「C4 安裝器」，沒改。
- 功能、C4 端腳本都和 v0.7 一樣；版本改成 0.8 / versionCode 8。
- `ic_launcher-512.png` 是 512×512 的預覽圖（不在專案裡，只是給你看）。

### 換了哪些檔（和 v0.7 比）

新增：`app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml`、`app/src/main/res/values/ic_launcher_background.xml`、`app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_foreground.png`
修改：`app/src/main/AndroidManifest.xml`、`app/build.gradle.kts`、`ui/MainActivity.kt`（版本字）、`net/ForkResolver.kt`（版本字）、`README.md`

用 Android Studio 開啟後若桌面圖示沒更新，先解除安裝舊版再裝，或重開機讓桌面重新讀圖示。


## v0.7 改了什麼：不用打字、刷機流程少幾步（Merlin 要求）

App 裡已經沒有任何要打字的確認。警告一律直接寫在畫面上、按鈕的正上方，按鈕上的字就是要做的事。
C4 端腳本的檢查一個都沒少（確認文字由 App 依按鈕自動帶入，腳本照樣比對；槽狀態、版本、onroad 等都在 C4 上重新檢查）。

### 進階降版（例：20.8 → 18.4）

| 步驟 | v0.6 | v0.7 |
|---|---|---|
| 打開進階降版 | 勾開關 → 跳警告對話框 → 按「我了解風險，打開」 | 警告寫在開關上方，勾「我了解風險，開啟進階 AGNOS 降版」就好 |
| 下載 fork | 按「開始安裝」 | 一樣 |
| 裝置檢查（唯讀） | 下載完要自己按「檢查目標 AGNOS…」 | **下載完自動開始**（只讀，不寫任何分割區）；失敗或結果不對時才出現「重新檢查」 |
| 刷到備用槽 | 按「降版 18.4」→ 跳最後確認 → 按「開始刷寫」 | 紅字警告在按鈕上方，**按「降版 18.4」就開始** |
| 切換 openpilot | 按「切換」→ 確認對話框 | 說明寫在畫面上，按「切換」就切（onroad 時 C4 會自己拒絕） |
| 重開機 | 按「重開 C4」→ 確認對話框 | 說明寫在畫面上，按「重開 C4」就重開 |

從打開開關到重開機，原本要按 10 下（含 4 個對話框），現在 5 下。

### 一般 AGNOS 升級（下載後才發現要刷）

按鈕改成「刷 AGNOS x.y 到備用系統槽」，說明寫在按鈕上方，按一次就開始（原本還要再按對話框的「同意並開始」）。

### 清除舊 AGNOS 槽

不用打字「清除 _a」了：警告畫面最下面的按鈕就寫「清除 _a」，按下去就開始（不會再問一次）。「同時把 boot_a 寫 0」還是要另外勾。
C4 端腳本照樣重新檢查：cmdline 和 abctl 的槽一致、目前的槽是預設而且開機成功、要清的槽就是畫面上那個、版本一樣、不是 onroad。

### 沒有改的對話框（不在刷機流程裡，或是刪了就回不來）

取消安裝（會刪暫存）、還原備份、刪除單份備份、清除全部備份（會列出大小）、校正時間、強制重刷同版本後的「切到剛刷好的槽（第二次確認）」。

### 測試

假 C4 測試 181 項 × 兩種 adbd（20.8 的 256 KB、18.4 的 4096＋checksum）全部通過；`effective` 單元測試 19 項。
另外修了測試本身的一個時序問題（下載到 READY 時安裝服務可能還沒完全結束，測試改成等它結束再做下一步）。
沒有用 Android Studio 編譯過、沒有在手機上跑過；Kotlin 0 錯誤。

### 換了哪些檔（和 v0.6 比）

`app/src/main/java/tw/c4tools/installer/`：`ui/MainActivity.kt`、`c4/InstallJob.kt`（只改註解和一句錯誤訊息）、`net/ForkResolver.kt`（版本字串）
`app/src/main/assets/c4i/`：`c4i_agnos_flash.sh`、`c4i_slot_clear.sh`（只改註解和一句錯誤訊息）
`app/build.gradle.kts`（0.7 / versionCode 7）
`tools/verify/VerifyInstaller.kt`

---

## v0.6 改了什麼

### 1. AGNOS 18.4 的舊 adbd：長指令不會再被斷線

v0.5 實機報告：18.4 的 adbd 是版本 `0x01000000`、maxdata **4096**（20.8 是 256 KB）。
ADB 的 `shell:<指令>` 整條指令放在一個 OPEN 封包裡，不能分段；超過 4096 bytes 舊 adbd 會直接斷線。
v0.5 最長的指令（安裝前檢查）大約 2.9 KB，剛好沒超過，但隨時可能踩到。

- `AdbConnection`：送 OPEN 前先算大小，超過對方的 maxdata 就丟 `AdbPayloadTooLong`，**不送出**（不會把 adbd 弄斷）。
- `C4Session.sh()`：指令太長時，先用 sync 把指令推成 `/tmp/c4i-cmd-<時間>-<序號>.sh`（權限 600），
  再用很短的 `shell:` 執行它、拿 exit code、**執行完馬上刪掉**。短指令照舊直接送。
- 測試：整套假 C4 測試多跑一次「18.4 模式」（版本 0x01000000、maxdata 4096、會檢查 checksum），
  App 送出的**每一個**封包超過 4096 bytes 假 C4 就判失敗。

### 2. 日誌用詞

v0.5 報告裡「KIND PLAIN … 照原本的 manifest 刷」那行容易看成「退回原本的 18.4 manifest」。實際上那是刷寫前的複查：
輸入已經是換過 abl/boot 的實際清單，KIND PLAIN 表示「不會再被換一次」。現在日誌寫成：
「複查：用目前的 /data/openpilot 再算一次（輸入是上面那份實際 manifest；下面的 KIND PLAIN 代表不會再被換掉，屬正常）」，
結果依 `/data/openpilot` 有沒有 `agnos_tici.json` 寫「複查通過：…有／沒有 agnos_tici.json…刷寫內容不變」。

### 3. 進階降版：不用打字，改按「降版 <版本>」按鈕（Merlin 要求）

裝置檢查通過後，畫面上直接有一顆寫著「**降版 18.4**」（目標版本）的按鈕，按下去跳出一次最後確認，按「開始刷寫」才開始。
其他條件不變：進階開關要先打開、裝置檢查要 SUPPORTED 而且清單 sha256 對得上；C4 端腳本一樣會檢查確認文字等於「降版 <版本>」。
（下面「清除舊 AGNOS 槽」還是要打字確認，因為那個做完就沒有備援槽。要改成按鈕也可以，說一聲就好。）

### 4. 清除全部備份

「備份與還原」多一顆「清除全部備份（N 份）」：
- 先列出每一份備份和大小、合計可以空出多少，按確認才刪。
- 只刪 `/data/c4i/backup/` 底下的 `openpilot-*`（和它的 `.continue.sh`）。C4 這邊會再確認每一份的實際路徑在備份資料夾裡面、
  不是 `/data/openpilot`；捷徑指到別處的一律略過。**`/data/openpilot` 絕對不碰。**

### 5. 清除舊 AGNOS 槽（進階，C4 資訊 → 「清除舊 AGNOS 槽（進階）」）

把**目前沒在用的那個 A/B 槽**（你現在是 `_b` 開機、`_a` 是 18.4）處理掉，讓 C4 不會再開進舊系統。

**做完之後 C4 沒有備援槽**：目前的系統壞掉就開不了機，只能用 flash.comma.ai 重刷。

先讀、再擋（App 和 C4 腳本各做一次，C4 不相信 App 的結論）：
- 目前開機的槽同時看 `/proc/cmdline` 的 `androidboot.slot_suffix` 和 `abctl --boot_slot`，兩個不一樣就拒絕。
- GPT 裡目前的槽必須：是預設槽（active=1）、已確認開機成功（success=1）、沒被標成不可開機、優先順序 ≥ 1。
  **如果現在是 A/B 退回、或剛切過槽還沒重開機（開在不是預設的槽），一律拒絕**，不會去動另一個槽。
- 另一個槽不能是「下次開機要開的槽」。
- 畫面會寫：目前的槽和版本、要清的槽和它的版本（用 `debugfs -c` 唯讀讀它 system 分割區的 `/VERSION`，讀不到就看安裝器的 agnos.log，再讀不到就寫「?」）、GPT 狀態。
- 強烈警告 → 按「清除 _a」（v0.7 起；v0.6 是打字）。C4 腳本再檢查：沒有其他安裝器工作、不是 onroad、確認文字對、目前的 AGNOS 版本和畫面上的一樣。

做的事（刻意選最保守的）：
1. **用 AGNOS 自己的 `abctl --set_unbootable`** 把舊槽標成「不可開機」。這只改 GPT 裡 `boot_<舊槽>` 那一格的屬性位元
   （清掉 priority/active/retries/success、設 unbootable），**不動任何分割區的資料**。
   做完重讀 GPT：舊槽必須是 unbootable=1，而且**目前的槽屬性一個位元都不能變**，否則停下並警告先不要重開機。
   如果你這版 AGNOS 的 abctl 不支援這個選項，腳本會發現沒標成功，直接停下，什麼都沒改。
2. **選項（預設不勾）**：再把 `boot_<舊槽>` 整個寫 0。寫之前檢查路徑、大小（1–256 MB 的整數 MB）、沒有被掛載、和目前的 boot 不是同一個裝置；寫完逐位元組比對。
   這樣即使 GPT 屬性哪天被改回來，那個槽也開不起來。

為什麼不做更多：
- 不碰 `xbl`、`xbl_config`、`abl`、`aop`、`devcfg`：這些是開機鏈韌體，弄壞了連 fastboot 都可能進不去。
- 不碰 `system_<舊槽>`：寫 0 要好幾 GB、很久，而且沒有好處。
- **不會多出 `/data` 空間**：A/B 槽是固定大小的分割區，清掉不會變成 `/data` 的空間。要空間請用「清除全部備份」。
- 之後 openpilot 的 AGNOS 更新會照常把新版刷到這個槽、再設成可開機（`set_active` 會清掉 unbootable），所以這個槽之後還能用。

### 6. 重開機後還顯示「已切換，等待重開機」

v0.5 報告最後的狀態檔還是「SWITCHED 已切換，等待重開機」，其實已經重開過了。現在切換／還原完成時會記下當時的 `boot_id`
（`/proc/sys/kernel/random/boot_id`，每次開機都不同），App 比對現在的 `boot_id`，不一樣就顯示「已經重開機過了」並給「重開機後驗證」。
不看時鐘，因為 C4 沒網路時開機後時鐘常常差好幾個月。

### 7. 校正時間的提醒

v0.5 報告裡按「校正時間」後 openpilot 自己重啟了一次（時間一下跳了約兩個月）。確認對話框現在會說明：
openpilot 可能會重新啟動、C4 螢幕會暗掉或回到開機畫面幾十秒，屬正常；行駛中不要校正。

### 8. 還沒驗證的

- `abctl --set_unbootable` 在你 C4 上的 18.4 / 20.8 實際支不支援：照 agnos-builder 的原始碼是支援的，但沒在實機上跑過。不支援時腳本會停下、什麼都不改。
- 長指令的 `/tmp` 腳本檔方式只在假 C4 測過。
- 沒有用 Android Studio 編譯過、沒有在手機上跑過。Kotlin 0 錯誤；假 C4 測試 181 項，20.8（256 KB）和 18.4（4096、檢查 checksum）兩種 adbd 各跑一次全部通過；`effective` 單元測試 19 項。

### 9. 換了哪些檔

`app/src/main/assets/c4i/`：`c4i_slot_clear.sh`（新）、`c4i_agnos_check.py`、`c4i_agnos_flash.sh`、`common.sh`、`preflight.sh`、`switch.sh`、`restore.sh`
`app/src/main/java/tw/c4tools/installer/`：`adb/AdbConnection.kt`、`c4/C4Session.kt`、`c4/InstallJob.kt`、`c4/Preflight.kt`、`ui/MainActivity.kt`、`net/ForkResolver.kt`
`app/build.gradle.kts`（0.6 / versionCode 6）
`tools/verify/`：`VerifyInstaller.kt`、`fake_c4.py`、`setup_fake_root.sh`、`run_verify.sh`

---

## v0.5 改了什麼：dplcc 這類「依機型換 abl/boot」的 fork

### 1. dplcc 在 mici 上實際會刷什麼（herizon1054/openpilot @1cd2a94）

- `system/hardware/tici/agnos.py` 第 316–318 行：讀 `/sys/firmware/devicetree/base/model`，取「comma 」後面的字，**只有 tizi** 直接用原本的 `agnos.json`。
- 第 320–337 行：其他機型（mici、tici）從 `/data/openpilot/system/hardware/tici/agnos_tici.json` 拿 `abl`、`boot`，換掉 `agnos.json` 裡同名的兩項；檔案不存在或不是 JSON 就用原本的。
- 刷寫（第 276–278 行）、驗證（第 306–308 行）、切槽（第 260–262 行）都會先經過這段。
- `launch_chffrplus.sh` 第 21–27 行開機時：`/VERSION` 和 `AGNOS_VERSION`（`launch_env.sh` 預設 18.4）不同就 `agnos.py --verify agnos.json`，不通過就用 updater 重刷。這段不分機型。

所以 C4（comma mici）切到 dplcc 後裝的是：18.4 的其他分割區 ＋ `agnos_tici.json` 的 abl 和 boot。
v0.4 遇到這種 fork 一律擋下；v0.5 改成照這個實際內容檢查和刷寫。

### 2. 做法

- `c4i_agnos_check.py effective`（新）：**只做靜態分析，不執行 fork 的程式碼**，認出「和 dplcc 完全一樣寫法」的 `restore_partitions`，
  照它的規則算出這台實際會刷的清單，寫到 `/data/c4i/agnos.effective.json`。
  - 認得的條件很嚴：只讀裝置樹型號和 `/data/openpilot/...json` 兩個路徑、只換 abl/boot、機型判斷是 `split('comma ')[-1] == '<機型>'`、
    最後依名稱替換，而且 `agnos.py` 其他地方只有 `update = restore_partitions(update)`。差一點就當成不認得，降版和 v0.4 一樣擋下（BLOCKED）。
  - 和真的 dplcc `agnos.py` 實際執行 `restore_partitions` 比對過：mici／tici／tizi × agnos_tici.json 有／沒有，6 種結果都一樣。
- **裝置檢查**改成檢查這份實際清單的 boot（dplcc 在 mici 上就是 agnos_tici.json 那顆 `boot-0191529a…`）。
  結果是 `SUPPORTED 18.4 <實際清單 sha256> OVERRIDE`。畫面會寫：boot 已檢查，**abl 也會換成 agnos_tici.json 的版本，沒辦法檢查**。
- **刷寫**改用同一份實際清單（安全規則檢查、刷寫、刷完驗證都用它），降版仍然要：開進階開關、打字「降版 18.4」、裝置檢查 SUPPORTED 且 sha256 對得上。
- **刷寫前多一道確認**：dplcc 的 `agnos.py` 刷寫時讀的是「目前的」`/data/openpilot` 裡那份 `agnos_tici.json`（還不是暫存裡的）。
  腳本會對目前的 `/data/openpilot` 用同一規則再算一次，結果必須和實際清單一模一樣，不一樣就在寫任何分割區之前停下。
  （你現在的 `/data/openpilot` 是 Candy，沒有這個檔，所以不會影響。）
- 刷好的備用槽就是 dplcc 開機時 `--verify` 會比對的內容，所以切過去後第一次開機驗證會直接通過、切槽，不會再用 updater 重刷。
- v0.4 的記憶體修正（`c4i_launch.sh`、1536M、刷前自我檢查）、暫停 openpilot、GPT 槽狀態、agnos.log 都保留。

### 3. 還沒驗證的

- `agnos_tici.json` 的 abl（`32a2174b…`）能不能在 mici 上用：沒有可以從檔案判斷的方法。boot 的裝置樹檢查只說明「核心帶了 mici 的裝置樹」，不保證螢幕、相機、panda 都正常。
- 我這邊下載不到 comma 的映像檔，所以那顆 boot 到底有沒有 mici，要你在 C4 上跑裝置檢查才知道。
- 沒有用 Android Studio 編譯過、沒有在手機和 C4 上跑過。Kotlin 0 錯誤；假 C4 測試 139/139；`effective` 單元測試 19 項（加上真的 dplcc agnos.py 共 27 項）。

### 4. 換了哪些檔

`app/src/main/assets/c4i/`：`c4i_agnos_check.py`、`c4i_agnos_devcheck.sh`、`c4i_agnos_flash.sh`
`app/src/main/java/tw/c4tools/installer/`：`c4/InstallJob.kt`、`ui/MainActivity.kt`、`net/ForkResolver.kt`
`app/build.gradle.kts`（0.5 / versionCode 5）
`tools/verify/`：`VerifyInstaller.kt`、`setup_fake_root.sh`、`run_verify.sh`、`test_effective.py`（新）

---

# 以前的版本


## v0.4 改了什麼（v0.3 實機降版 18.4 失敗之後）

### 1. 刷寫被砍掉的真正原因，和修法

v0.3 在 C4 上刷 `system` 分割區時，每次大約 4 秒就被砍（agnos.log 只有一行 `Killed`）。C4 的 dmesg 是
`Memory cgroup out of memory: Kill process (python3) … anon-rss:122588kB`。

AGNOS（agnos-builder）有兩個記憶體上限：
- `/usr/lib/systemd/system/service.d/background.conf`：**每一個**背景服務 `MemoryMax=128M`，`systemd-run` 開的暫時服務也算。
- `/usr/lib/systemd/system/system.slice.d/background.conf`：整個 `system.slice` 512M。

agnos.py 刷 `system` 時會把一整塊 sparse 資料讀進記憶體，超過 128M 就被砍。被砍時 python 用了約 122 MB 匿名記憶體＋14 MB 檔案，正好是 128M。
C4 整機其實還有約 2.3 GB 可用。

v0.4 的做法（新檔 `c4i_launch.sh`），只影響安裝器自己的服務：
1. 在 `/run/systemd/system/<服務>.service.d/` 放一個指向 `/dev/null` 的 `background.conf`。
   AGNOS 自己的 app 服務也是這樣蓋掉那個 128M。`/run` 在記憶體裡，重開機就消失。
   安裝器不改 `system.slice`，也不改 AGNOS 的任何設定檔。
2. 用 `systemd-run --slice=c4i.slice -p MemoryMax=…` 啟動，放在自己的 slice，不在 system.slice 下面。仍然有上限：
   - 刷 AGNOS：1536M
   - 下載 fork：1024M
   - 裝置檢查：512M
3. 啟動後再用 `systemctl set-property --runtime <服務> MemoryMax=…` 設一次，以防第 1 步沒被讀到。
4. **刷寫腳本開始前自己檢查**：從 `/proc/self/cgroup` 往上讀每一層的 `memory.max`，實際上限要至少 1024 MB。
   最多等 15 秒，還不夠就停下，訊息是「這個工作的記憶體上限只有 N MB，沒有寫任何分割區」。
   系統可用記憶體低於 700 MB 也會停下，並建議勾選「暫停 openpilot」。

### 2. 可選：刷寫期間暫停 openpilot（v0.10 起改成一律暫停，見最上面）

確認頁、刷寫前、重試時都有勾選框「AGNOS 刷寫期間暫停 openpilot」，**預設不勾**。
勾選後，C4 腳本會在刷寫前執行 `systemctl stop comma`（C4 畫面會暫時關掉）。
不論成功或失敗，腳本結束時都會執行 `systemctl start comma`。
只有在 C4 整機記憶體不夠時才需要勾；一般情況 C4 有約 2.3 GB 可用，不用暫停。

### 3. 失敗訊息改成真的讀槽狀態

v0.3 的失敗訊息寫死「另一個槽保持不可開機」，沒有真的去讀。
v0.4 用 `c4i_agnos_check.py slots` 唯讀讀出 GPT 裡 boot_a / boot_b 的開機屬性（位元定義和 abctl 一樣，只用 `os.pread`）。
刷寫前、刷寫後、失敗時都會讀，寫到 `/data/c4i/slots.txt`。
失敗訊息會變成例如：

> 刷寫失敗 3 次，目前的槽 _b 沒動。槽狀態：_a：不可開機；_b：預設開這個槽，已確認正常（目前使用中）

### 4. 報告多了兩段

存報告時，App 會從 C4 唯讀讀兩樣東西放進報告（沒連線時略過）：
- **現在的 GPT 槽狀態**
- **agnos.log 的最後 12000 位元組**

報告標頭是「C4 安裝器報告 v0.4」。

### 5. 擋下「刷寫時會自己改 manifest」的 fork（dplcc 的情況）

dplcc（herizon1054/openpilot）的 agnos.py 有 `restore_partitions()`：
- 用 base64 藏起裝置樹路徑和 `/data/openpilot/system/hardware/tici/agnos_tici.json`；
- 不是 tizi 時，用那個檔案裡的 abl/boot 換掉 agnos.json 的內容；
- `flash_agnos_update`、`verify_agnos_update`、`swap` 三個函式都會這樣做。

所以實際刷的、和切過去後開機檢查用的分割區清單，都不是裝置檢查看過的那一份。

v0.4 新增 `c4i_agnos_check.py rewrites <agnos.py>`。它只用 Python 的 `ast` 讀程式碼，不執行 agnos.py 的任何函式。
有下列任一種寫法就判定「會改寫」：
- 用 base64 解出隱藏字串
- 讀裝置樹
- 另外讀別的 .json 路徑
- 在 `flash_agnos_update` / `verify_agnos_update` / `swap` 裡讀完 manifest 又把它換掉

判定為「會改寫」時：
- 裝置檢查結果變成 `BLOCKED`，App 不給降版確認。
- C4 端刷寫腳本的降版關卡也會再檢查一次，就算 devcheck.state 被改成 SUPPORTED 也拒絕。
- 不是降版時只在 agnos.log 記一行注意。

我用真的檔案測過：
- dplcc @1cd2a94 的 agnos.py：判定會改寫（5 個原因）。
- comma 官方 release3、sunnypilot release-c3 的 agnos.py：判定不會改寫。

### v0.4 沒有驗證的事

- 沒有用 Android Studio 編成 APK，也沒有在手機或 C4 上跑過。
- `c4i_launch.sh` 在真的 systemd 上的效果沒有驗證：`/run` 的 drop-in 是否不用 daemon-reload 就生效、set-property 是否立刻生效，我都沒辦法在電腦上測。
  所以刷寫腳本開始前會自己檢查實際上限；沒解除時會停下、不寫任何分割區，報告會寫出實際上限是多少。
- agnos.py 刷 system 實際最高用多少記憶體沒有量過（1536M 是估計，C4 可用約 2.3 GB）。
- `rewrites` 是規則式檢查，只認得上面幾種寫法；換一種寫法改 manifest 的 fork 可能抓不到。

### 測試

`tools/verify` 假 C4 測試 **118/118 通過**（v0.3 是 95 項）。新增的測試：
- 假的 cgroup（不放寬就是 128M）、假的 GPT、假的 meminfo；
- 像 dplcc 的 forke（BLOCKED、偽造 SUPPORTED 也被拒）；
- 記憶體沒解除時刷寫前停下、可用記憶體太少時停下；
- 暫停/恢復 openpilot；
- 失敗訊息帶真的槽狀態；
- 報告讀 GPT 與 agnos.log。

**任何真實裝置都沒有被刷寫。**

---


## v0.3 改了什麼：進階 AGNOS 降版開關

v0.2 把 AGNOS 降版一律擋下。v0.3 加一個**預設關閉**的進階開關，打開後也要過三關才會刷：

1. **確認頁**：fork 要的 AGNOS 比 C4 舊時，仍顯示「預設不能安裝」。下面多一個「開啟進階 AGNOS 降版」勾選框，
   勾的時候先跳出完整警告，按「我了解風險，打開」才算數。打開後只會**下載 fork**，不會刷 AGNOS。
   這個開關不存檔：App 重開後要重新從「選擇要安裝的軟體」開始。
2. **裝置檢查（唯讀）**：下載完成後按「檢查目標 AGNOS 是否支援這台 C4」，在 C4 上跑 `c4i_agnos_devcheck.sh`，
   結果寫在 `/data/c4i/devcheck.state`：
   - `SUPPORTED`：才會出現下一步。
   - `UNSUPPORTED`：目標 AGNOS 沒有這台的裝置樹，不能刷。
   - `UNKNOWN`：對照組失敗（見下面），無法判斷，不能刷。
   - `ERROR`：下載或雜湊錯誤，不能刷（可以重新檢查）。
3. **打字確認**：通過檢查後顯示完整警告，要一字不差輸入「降版 18.4」（版本換成目標版本），按鈕才會亮；
   按下去還有最後一次確認對話框。之後才把 AGNOS 刷到**備用槽**（目前開機的槽完全不動）。

C4 端 `c4i_agnos_flash.sh` 自己也會再擋一次（就算有人繞過 App）。三個條件全部符合才放行，否則拒絕降版、不寫任何分割區：
- `ALLOW_DOWNGRADE=1`
- `CONFIRM_TEXT` 等於「降版 <目標版本>」
- `devcheck.state` 是 `SUPPORTED <目標版本> <這份 agnos.json 的 sha256>`。manifest 檢查後被換掉也會被擋。

### 怎麼判斷「這個 AGNOS 有 mici 的映像」

AGNOS 的 manifest（agnos.json）裡沒有「支援哪些機型」的欄位，所以 App 看的是 boot 映像本身。
agnos-builder 的 `build_kernel.sh` 會把核心和裝置樹（DTB）接在一起（`Image-dtb`），再用 mkbootimg 包成 boot.img。
每個 DTB 都有 `model` 字串，comma 4 的是 `comma mici`（agnos-builder 的開機程式也是用 `/sys/firmware/devicetree/base/model` 裡有沒有 mici 來分辨機型）。

`c4i_agnos_devcheck.sh` 的做法：
1. 讀這台 C4 的 `/sys/firmware/devicetree/base/model`（例如 `comma mici`）。
2. **對照組**：唯讀掃描目前開機槽的 boot 分割區（`/dev/disk/by-partlabel/boot_a` 或 `boot_b`）。
   必須同時找到 DTB 標頭（`d00dfeed`）和這個型號字串。找不到就是 `UNKNOWN`，表示這個方法在這台機器上不成立，一律不放行。
3. **目標**：從 fork 的 agnos.json 取 `boot` 那一項，邊下載邊解壓。不存檔，約數十 MB，經手機上網時會用手機流量。
   核對 `hash_raw`，再找同一個型號字串和 DTB 標頭。

### 這個檢查「不能」保證的事（沒有驗證）

- 有裝置樹只代表**核心認得這塊板子**。螢幕、相機、panda、各種驅動和系統程式是否正常，這個檢查看不出來。
- 我沒有拿真的 C4 boot 分割區或真的 AGNOS boot 映像跑過這個檢查。對照組就是為了防止「方法本身不成立」：
  真機上若找不到，會顯示「無法判斷」而不放行。
- agnos.json 的格式如果改了（例如 boot 不再是單一項目），檢查會報錯而不放行。

### 降版可能的結果（App 裡也會完整顯示）

1. **開不了機**：A/B 會在幾次失敗後自動退回目前的槽。
2. **開得了機但硬體異常**（例如螢幕黑、相機或 panda 不動）：不會自動退回。
   需要自己還原備份、切回舊槽，或重刷。
3. **最壞情況**：要接電腦進 EDL，用 flash.comma.ai 整台重刷，C4 上的資料會全部清空。

### 這次的檔案

- 新增 `app/src/main/assets/c4i/c4i_agnos_devcheck.sh`。
- 修改的檔案：
  - `c4i_agnos_check.py`：新增 `devcheck` 模式。
  - `c4i_agnos_flash.sh`：降版三道關卡。
  - `common.sh`：新增 `c4i_find_agnos`、`c4i_target_agnos`、`c4i_model`。
  - `C4Session.kt`：推送新腳本。
  - `InstallJob.kt`：`allowDowngrade`、`DowngradeAck`、`DevcheckResult`、`startDevcheck`。
  - `MainActivity.kt`：開關、檢查、警告、打字確認。
  - `ForkResolver.kt`、`build.gradle.kts`：版本號 0.3。
  - 測試檔。
- 假 C4 測試新增 22 項：
  - forkc（18.4、boot 映像有 mici）：SUPPORTED。沒開關、打錯字、檢查結果和 manifest 對不上都會被拒；
    三關都過才刷到 _b，_a 不動。
  - 對照組找不到型號：UNKNOWN。
  - forkd（18.4、boot 映像只有 tici）：UNSUPPORTED，有確認也被拒。
  - boot 映像壞掉：ERROR。
- 結果：**95 項全部通過**。Kotlin 用 kotlinc 2.0.21 對 Android 15 API 編譯 0 錯誤。
- 一樣**沒有**用 Android Studio 編譯過，也**沒有**在手機或 C4 上跑過。**我沒有在任何真的裝置上刷寫或切槽。**

`files/` 裡是 v0.3 換掉或新增的檔案，結構和專案相同，可以直接覆蓋 v0.2；或直接用新的整包 zip。

---

（以下為 v0.2 說明）


## v0.2 改了什麼（2026-12-14 第一次實測後）

第一次在 C4（comma mici、AGNOS 20.8-sunnypilot.1、_b 槽）上實測：連線、安裝前檢查、下載 herizon1054/openpilot dplcc 到 READY 都成功。
接著 App 自動開始把 AGNOS 18.4 刷到備用槽，在唯讀檢查階段就失敗（`agnos.py --help` 載入失敗），**刷寫迴圈沒有開始，備用槽沒有被寫**。

1. **AGNOS 降版一律擋下**（App 與 C4 腳本兩邊）。fork 要的 AGNOS 比 C4 舊時：確認畫面不能開始安裝、
   下載完也不給切換（切換後 fork 的開機腳本會發現 /VERSION 不同，自己跑 updater 去裝舊版），只能刪除暫存。
   `AgnosConsent` 遇到降版直接建立失敗；`c4i_agnos_flash.sh` 也會拒絕（就算有人繞過 App）。
2. **agnos.py 照開機腳本的方式執行**：在 fork 目錄、`PYTHONPATH=fork 目錄`。新版 agnos.py 第一行就
   `import openpilot.system.updated.casync…`，v0.1 沒設 PYTHONPATH 所以載入失敗。（common.sh 新增 `as_user_in`）
3. 下載完成後若 C4 上 launch_env.sh 的 AGNOS 版本和你同意的不同，不自動開始刷寫。
4. 「取消」現在真的會刪除 /data/c4i/stage（切換或還原進行中時不能取消）。
5. comma adbd 每個 stream 會回 2–3 次 CLSE：晚到的重複 CLSE 不再寫日誌，只在統計裡計數。
6. 安裝前檢查：IsOnroad 沒有值但 IsOffroad=0 時顯示警告（實測時就是這樣）。
7. 假 C4 測試新增：降版 fork（App 拒絕同意、腳本拒絕刷寫、沒有寫任何分割區標記）、
   假 agnos.py 也會 `import openpilot.*`（沒有 PYTHONPATH 就失敗，和真的一樣）。**73 項全部通過。**

v0.2 換掉的檔案在 `files/`，結構和專案相同，可以直接覆蓋；或直接用新的整包 zip。

---

（以下為 v0.1 說明，內容仍適用）

# C4 安裝器 v0.1

用手機（USB 主控端）透過 ADB 把 openpilot / fork 裝到 comma 4（C4，mici）。
依照設計文件 v0.2（`c4-installer-design.md` 第 6–10、13、15 節）寫成，走「路線 A2」：
手機用 ADB reverse 開一個 HTTP CONNECT 代理，C4 經手機上網，自己 `git clone`。

> 這一版**沒有**在 Android Studio 編譯過，也**沒有**在手機或 C4 上跑過。
> Kotlin 原始碼已用 kotlinc 2.0.21 對 Android 15 API 編譯通過（0 錯誤），
> 流程邏輯在電腦上用「假的 C4」跑過 67 項測試（見下方「驗證了什麼」）。

---

## 1. 用 Android Studio 編譯

1. 解壓縮 `c4-installer-v0.1.zip`，Android Studio → **Open** → 選 `C4Installer` 資料夾。
2. 等 Gradle Sync 完成（AGP 8.7.3、Kotlin 2.0.21、Gradle 8.11.1，沒有任何第三方套件）。
3. **Build → Build App Bundle(s) / APK(s) → Build APK(s)**，或直接按 Run 裝到手機。
4. 需求：手機 Android 8.0 以上（minSdk 26），支援 OTG。targetSdk 35。

如果 Gradle Sync 報版本問題，把 `build.gradle.kts`（根目錄）裡的 AGP / Kotlin 版本改成你 Studio 已有的版本即可，程式碼沒有用到新版專屬功能。

---

## 2. 使用流程（App 內的畫面）

1. **C4 開啟 ADB**（設定 → 開發者 → ADB）。
2. 手機接 C4。手機的「USB 偏好設定 → USB 控制方」要選 **這部裝置**。
   App 會讀系統的 USB 狀態，若手機被當成裝置（host_connected=false）會直接告訴你要切換。
3. **連線**：App 只送一次 CNXN（第二次 CNXN 會卡死 comma 的 adbd，這是之前測試確認的）。
   若連不上，會提示「到 C4 把 ADB 開關關掉再打開」。
4. **安裝前檢查**（唯讀，不改 C4 任何東西）：型號、root、AGNOS 版本、剩餘空間（< 3 GB 擋下）、
   是否 onroad（擋下）、目前 openpilot 分支與 commit、continue.sh 是否官方版、必要工具、
   C4 時間是否差太多、C4 自己能不能上網、是否有進行中的工作、備份清單。
5. **選版本**：預設 `commaai/release-mici`、`commaai/nightly`，或輸入
   `使用者/分支`、`https://installer.comma.ai/使用者/分支`、GitHub 網址。
   `release3` 會自動換成 `release-mici`。App 會列出分支、讀 fork 需要的 AGNOS 版本、檢查 agnos.json。
6. **確認畫面**：顯示要裝什麼、AGNOS 是否要換（要換就必須勾同意；降版要再勾一次）、
   是否讓 C4 開機自動啟動 adbwatch（見第 4 節）。
7. **下載**：C4 用 `systemd-run` 在背景跑 `install.sh`，下載到 `/data/c4i/stage/openpilot`，
   **目前的 `/data/openpilot` 完全不動**。拔線、App 關掉都不影響下載；再接上會接著顯示進度。
8. **AGNOS**（只在 fork 需要不同版本、且你在確認畫面勾了同意時）：
   用 fork 自己的 `agnos.py` 刷到 **另一個槽**，不切槽、不重開機。失敗最多重試 3 次。
9. **切換**（再確認一次）：停 openpilot → 目前的版本搬到 `/data/c4i/backup/openpilot-時間` →
   新版本搬到 `/data/openpilot` → 寫 `continue.sh`。任何一步失敗就自動搬回。
10. **重開機**（再確認一次）。重開後 App 可以「驗證」：manager 是否在跑、commit、分支、AGNOS 版本、目前的槽。
11. **還原**：備份清單裡任何一份都可以還原（或刪除），也要確認。

所有會改動 C4 的步驟（切換、AGNOS 刷寫、切槽、還原、刪備份、校時、重開機）都在確認對話框之後才執行。
AGNOS 同意**不會**記住，每次安裝都要重新勾。

---

## 3. AGNOS 與「強制模式」

- **一般模式**：fork 需要的 AGNOS 和目前一樣就跳過；不一樣才刷另一個槽。切換 + 重開機後，
  fork 的 launch 腳本會照它自己的流程處理（跟官方安裝相同）。
- **強制模式**（確認畫面的「強制重刷 AGNOS」）：版本相同也重刷另一個槽；切換完成後，
  App 會再跳一次確認，才執行 `agnos.py --verify`（驗證通過才會切槽）。
- 程式碼裡**沒有**直接呼叫 `abctl --set_active`，切槽只透過 fork 自己的 `agnos.py --verify`。

### 從你給的三個壓縮檔參考了什麼

| 來源 | 用在哪裡 |
|---|---|
| agnos-builder | `abctl` 的行為（set_active 會重試、失敗時仍回傳 0 → 不能只看回傳值）、`/dev/sd*` 的 disk 群組權限、comma 在 disk 群組、AGNOS 20.8、comma adbd 修改（VID 04D8 / PID 1234 「NCM+ADB」、root:/reboot:/remount:）。App 用這些決定：刷寫以 comma 身分跑 fork 的 agnos.py、切槽後一律用 `abctl --boot_slot` 與 `/VERSION` 重新驗證。 |
| flash（flash.comma.ai） | comma four 進 EDL 後是 USB `3801:9008`（comma 3/3X 是 `05c6:9008`），刷寫會清空整台。 |
| qdl.js | EDL 的 Sahara / Firehose 流程，需要對應機型的 programmer。 |

**決定：EDL 刷機不放進 App。** App 只會偵測到 `3801:9008` / `05c6:9008`，
然後告訴你「C4 在 EDL 模式，請用電腦開 flash.comma.ai（會清空所有資料）」。
原因：需要 programmer 檔、會清空 C4、出錯時沒有任何退路，手機 App 不適合做。

---

## 4. adbwatch（解決「每次都要開關 ADB」）

- **等級 1（預設開啟）**：每次連線後，App 在 C4 上用 `systemd-run` 啟動 `adbwatch.sh`
  （USB 拔掉時重啟 adbd），只到 C4 重開機為止。
- **等級 2（確認畫面勾選）**：寫進 `continue.sh`，C4 每次開機都會啟動 adbwatch。
  不勾就寫官方原本的兩行 `continue.sh`。
- 這部分在真的 C4 上還沒測過（設計文件 §14 的 T3）。

---

## 5. 驗證了什麼、沒驗證什麼

### 已驗證（在雲端 Linux 電腦上）
- 全部 Kotlin（約 3400 行）用 kotlinc 2.0.21 對 Robolectric android-all（Android 15）編譯，0 錯誤。
- C4 端腳本全部 `bash -n` 語法檢查通過。
- `tools/verify/`：`fake_c4.py` 是一個假的 comma adbd（第二次 CNXN 會直接報錯、shell、sync、
  reverse:forward、嚴格檢查流量控制），`setup_fake_root.sh` 建一個假的 C4 根目錄（假 systemd-run、
  假 abctl、假 agnos.py，只會在 `/tmp/c4fake/dev` 寫標記檔），`VerifyInstaller.kt` 直接呼叫 App 本身的類別跑完整流程。
  **67 項全部通過**，包括：
  - 一次 CNXN 連線、shell 結尾標記取得 exit code、stderr、多行輸出
  - 安裝前檢查**沒有改動 /data 任何檔案**
  - 反向代理：5 MB 往返內容相同、同時 4 條連線 + 10 次 shell、22 埠 → 403、非 CONNECT → 405、連不到 → 502、
    關閉後 C4 端不再監聽、ADB 照常可用
  - 下載到 READY（以 comma 身分、暫存目錄、舊版不動）、onroad 時切換被擋下、切換、備份、continue.sh 等級 2
  - AGNOS：失敗 3 次 → FAILED、重試成功 → 只刷另一個槽、強制模式第二次確認後才 `--verify` 切槽
  - 還原（含 continue.sh）、拒絕不合法的備份名稱、取消、重開機用 2 秒計時器
- 測試中抓到並修正的問題：
  1. 安裝前檢查裡 `git status` 會以 root 改寫 C4 上 `/data/openpilot/.git/index` → 改用 `--no-optional-locks`。
  2. `common.sh` 在 `set -u` 下 `source /etc/profile` 可能讓腳本直接結束 → 拿掉，改成明確設定 PATH。
  3. AGNOS 設定檔寫死路徑 → 改成腳本自己決定預設路徑。

### 沒有驗證
- **沒用 Android Studio / AGP 編譯過**（雲端連不到 Google Maven），也沒有在手機上執行過，畫面沒看過實際樣子。
- **真的 C4 上的 ADB reverse**（設計文件 T1）：comma 的 adbd 是否支援 `reverse:forward` 還不知道。
  如果不支援，App 會顯示 E-PROXY；這時 C4 必須自己有網路（Wi-Fi）才能下載。
- 真的 systemd、runuser、git-lfs、C4 上的 Python 版本。
- **AGNOS 刷寫與切槽從來沒有在任何真的機器上跑過**，只對假的 agnos.py 測過。
- adbwatch 等級 1 / 2 在真的 C4 上的效果（T3）。
- ForkResolver 連真的 GitHub 讀分支 / AGNOS 版本（只測了離線解析）。

建議第一次實測順序：連線 → 安裝前檢查 → 選 `commaai/release-mici`（AGNOS 相同，不會碰 AGNOS）→
下載 → 看 E-PROXY 是否出現 → 切換前先停下來看 `/data/c4i/install.log`。

---

## 6. 檔案結構

```
app/src/main/java/tw/c4tools/installer/
  adb/   AdbMessage, AdbCrypto, AdbSync（沿用測試 APK v4）、AdbConnection（加了通道、reverse）、AdbChannel（新）
  usb/   UsbAdbTransport（沿用 v4）、UsbLink（新：手機角色、找 C4、偵測 EDL）
  c4/    C4Session、Preflight、InstallJob（含 AGNOS 同意物件）
  net/   ReverseProxy（HTTP CONNECT，只允許 443）、ForkResolver（GitHub 分支 / AGNOS 版本）
  ui/    MainActivity（全部畫面）、Ui、ReportSaver（報告存到 Download/C4Installer）
app/src/main/assets/c4i/   C4 端腳本：preflight / install / switch / restore / agnos_swap /
                           c4i_agnos_check.py / c4i_agnos_flash.sh / helper/adbwatch.sh
tools/verify/              電腦端驗證（Linux、需要 root）：fake_c4.py、setup_fake_root.sh、VerifyInstaller.kt、run_verify.sh
```

C4 上用到的路徑：`/data/c4i/`（腳本、狀態、log、暫存、備份）。解除安裝 App 不會刪這些；
不需要時可在 C4 上 `rm -rf /data/c4i`（備份也在裡面，先確認不要了）。
