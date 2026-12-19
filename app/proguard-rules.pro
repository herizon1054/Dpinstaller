# OpenPilot安裝器 R8/ProGuard 規則（v0.21，Merlin 要求加混淆）
#
# 這個 App 沒有任何第三方依賴，只用 Android SDK 和 Kotlin 標準函式庫，
# 也沒有用反射或 JNI 載入類別。所以 R8 預設規則其實就夠安全。
# 下面的 keep 規則是保守做法，確保混淆後 ADB 連線、USB、JSON、
# 以及用字串還原的 enum 都不會壞掉。

# 保留當機堆疊可讀（混淆後還能對照原始行號）。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- enum：有用字串還原（InstallJob.Kind.valueOf(head)）----
# R8 會重新命名 enum 常數，valueOf 比對的是常數名稱，所以要保留。
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
# 這個 App 的 enum 都可能被字串比對或還原，整個保留名稱最保險。
-keepnames enum tw.c4tools.installer.**

# ---- ADB 連線 / 加密（java.security、javax.crypto 是平台類別，不用動）----
# 只保留我們自己 ADB 層的類別名稱，方便看日誌、避免任何意外的反射。
-keep class tw.c4tools.installer.adb.** { *; }

# ---- USB 連線 ----
-keep class tw.c4tools.installer.usb.** { *; }

# ---- C4 工作邏輯（stage 字串、JobStatus、DeviceModel 等用字串解析）----
-keep class tw.c4tools.installer.c4.** { *; }

# ---- JSON（org.json 是平台內建，不需 keep；ForkResolver 只用 org.json）----
-keep class tw.c4tools.installer.net.** { *; }

# ---- Android 元件（Activity 由 Manifest 參照；AGP 預設已保留，這裡再保險）----
-keep class tw.c4tools.installer.ui.MainActivity { *; }

# UsbDevice 等平台 Parcelable 由系統處理，不需額外規則。
