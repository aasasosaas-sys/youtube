package app.offlineplayer

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** ファイル名に使えない文字を除き、長すぎる名前を縮める。 */
fun exportName(title: String, ext: String): String {
    val clean = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.')
    // ファイル名の上限は255バイト。連番や拡張子の分を残す
    val short = StringBuilder()
    var bytes = 0
    var i = 0
    while (i < clean.length) {
        val c = String(Character.toChars(clean.codePointAt(i)))
        bytes += c.toByteArray().size
        if (bytes > 200) break
        short.append(c)
        i += c.length
    }
    return "${short.trim().ifEmpty { "video" }}.$ext"
}

/** 保存済みのものを普通のファイルとして書き出す。動画はギャラリーに、音声は「ダウンロード」に入る。 */
class Exporter(private val context: Context, private val library: Library) {
    private val prefs = context.getSharedPreferences("export", Context.MODE_PRIVATE)
    private val running = MutableStateFlow<Set<String>>(emptySet())
    private val autoState = MutableStateFlow(prefs.getBoolean("auto", true))
    val busy: StateFlow<Set<String>> = running
    val auto: StateFlow<Boolean> = autoState

    fun setAuto(on: Boolean) {
        prefs.edit { putBoolean("auto", on) }
        autoState.value = on
    }

    fun start(item: Item) {
        if (item.key !in running.value) thread(name = "export") { run(item) }
    }

    /** 書き出しが終わるまで戻らない。結果は画面に短く表示する。 */
    fun run(item: Item) {
        running.update { it + item.key }
        val message = try {
            copy(library.file(item), item)
            if (item.kind == Kind.VIDEO) "ギャラリーに保存しました" else "「ダウンロード」フォルダに保存しました"
        } catch (e: Exception) {
            Log.w("Exporter", "書き出しに失敗", e)
            if ("ENOSPC" in e.toString()) "スマホの空き容量が足りません" else "ファイルとして保存できませんでした"
        } finally {
            running.update { it - item.key }
        }
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
    }

    private fun copy(file: File, item: Item) {
        val video = item.kind == Kind.VIDEO
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension) 
            ?: if (item.kind == Kind.VIDEO) "video/x-matroska" else "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, exportName(item.title, file.extension))
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val place = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(place, values) ?: throw IOException("作成できません")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("開けません")).use { out ->
                file.inputStream().use { it.copyTo(out, 1 shl 20) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private companion object { const val FOLDER = "オフライン再生" }
}
