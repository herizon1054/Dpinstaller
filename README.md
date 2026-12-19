# DP安裝器（DP Installer）

繁體中文 ｜ [English](README.en.md)

用一支 Android 手機，透過 USB 把 openpilot 或各家 fork 安裝到 comma 裝置上。手機當 USB 主機、走 ADB，不需要電腦。

> 這不是 comma.ai 的官方產品，和 comma.ai 無關。openpilot 是 comma.ai 的開源專案（MIT 授權）。

## 支援裝置
- comma 3（tici）
- comma 3X（tizi）
- comma 4（mici）

## 下載
到 [Releases](../../releases) 下載最新版 APK（檔名 `DP-Installer-vX.apk`），每個版本附 `.sha256` 可核對檔案。
手機要允許安裝來源不明的 App。

## 手機設定
插上裝置後，下拉通知欄 →「USB 偏好設定」→ 把「USB 控制方」設成「這部裝置」（讓手機當 USB 主機）。

## 兩種連線方式
**方式一（一般）— 已經裝好的裝置**
1. 裝置開機後接上手機。
2. 設定 → 開發人員 → 打開 ADB（已開就關掉再打開）。
3. 設定 → 裝置 → 重開機，開好後按「接上」。

**方式二（全新／重灌）**
裝置停在系統安裝「Connect to Wi-Fi」設定畫面時，選好 Wi-Fi、輸入密碼就能直接接手機安裝，不用把設定走完。

下載走裝置自己的 Wi-Fi，所以請先讓裝置連上網路（可連手機熱點）。

## 怎麼運作
App 用手機查 GitHub 分支和需要的 AGNOS 版本，讓裝置自己用 git 下載到暫存區（不動目前的 openpilot）；需要不同 AGNOS 時，經你同意才刷到備用槽；按「切換」換上新版再重開機；有問題可在「備份與還原」換回舊版。介面中英雙語，跟著手機系統語言。

## 風險聲明
這支 App 會對裝置寫入系統分割區並可刷寫 AGNOS。刷機本身有風險，最壞情況可能要用電腦開 flash.comma.ai 重灌（會清空資料）。**請自行承擔風險**，並確認你清楚每一步在做什麼。本專案作者與 comma.ai 對任何損壞不負責。

## 自行編譯
標準 Android Gradle 專案，無第三方依賴：

```
./gradlew assembleDebug      # debug 版
./gradlew assembleRelease    # 正式版（需設定簽章環境變數）
```

推送 commit 會自動建 debug APK（GitHub Actions）；推 `v*` tag 會自動建正式版並發到 Releases。

## 版權與致謝
- © 2026 herizon1054
- 圖示：eFiniLan
- 授權：[MIT](LICENSE)
- 開發與測試筆記：[docs/DEV-NOTES.md](docs/DEV-NOTES.md)
