package tw.c4tools.installer.ui
import tw.c4tools.installer.L

import tw.c4tools.installer.c4.Dev
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * 把報告存到手機的「下載」資料夾（Download/C4Installer/），並提供分享。
 * Android 10（API 29）以上用 MediaStore，不需要任何儲存權限；
 * Android 7～9 存到 App 專屬的外部目錄（Android/data/tw.c4tools.installer/files/Download/）。
 */
object ReportSaver {
    const val FOLDER = "C4Installer"

    class Saved(val name: String, val uri: Uri?, val location: String)

    fun save(ctx: Context, name: String, mime: String, content: String): Saved {
        val bytes = content.toByteArray(Charsets.UTF_8)
        // 也留一份在 App 私有目錄，方便「複製報告」與下次開啟時查看
        File(ctx.filesDir, "reports").apply { mkdirs() }.resolve(name).writeBytes(bytes)
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException(L.t("MediaStore.insert 回傳 null", "MediaStore.insert returned null"))
            cr.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IllegalStateException(L.t("無法開啟輸出", "Couldn't open output"))
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            cr.update(uri, values, null, null)
            return Saved(name, uri, L.t("下載/$FOLDER/$name", "Download/$FOLDER/$name"))
        } else {
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
            val f = File(dir, name)
            f.writeBytes(bytes)
            return Saved(name, null, f.absolutePath)
        }
    }

    /** 分享已存的報告檔；舊版 Android 沒有可分享的 content:// 位址時，改分享文字（過長會截斷）。 */
    fun shareIntent(saved: List<Saved>, fallbackText: String): Intent {
        val uris = saved.mapNotNull { it.uri }
        val i: Intent = when {
            uris.size == 1 -> Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
            uris.size > 1 -> Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "text/plain"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            else -> Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                val t = if (fallbackText.length > 90_000) fallbackText.substring(0, 90_000) + L.t("\n…（過長已截斷，完整檔案在 ${saved.firstOrNull()?.location}）", "\n...(too long, truncated; full file at ${saved.firstOrNull()?.location})") else fallbackText
                putExtra(Intent.EXTRA_TEXT, t)
            }
        }
        i.putExtra(Intent.EXTRA_SUBJECT, saved.firstOrNull()?.name ?: L.t("${Dev.n} 安裝報告", "${Dev.n} install report"))
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(i, L.t("分享安裝報告", "Share install report"))
    }
}
