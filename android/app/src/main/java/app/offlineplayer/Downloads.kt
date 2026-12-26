package app.offlineplayer

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class JobState { WAIT, RUN, ERROR }

data class Job(
    val target: Target, val kind: Kind, val title: String, val state: JobState = JobState.WAIT,
    val progress: Int? = null, val status: String = "順番待ち", val key: String = UUID.randomUUID().toString(),
)

/** 保存待ちの列。実際の処理はDownloadServiceのスレッドが[runAll]で行う。 */
class Downloads(private val context: Context, private val library: Library, private val exporter: Exporter) {
    private val state = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = state
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val tmp = File(context.filesDir, "tmp")
    @Volatile private var cleaned = false

    /** 追加できなければ、その理由を返す。 */
    fun add(text: String, kind: Kind): String? {
        val target = parseTarget(text) ?: return "YouTubeの動画か再生リストのURLを貼ってください"
        val title = if (target is Target.Video) target.id else "再生リスト"
        enqueue(target, kind, title)?.let { return it }
        start()
        return null
    }

    @Synchronized
    private fun enqueue(target: Target, kind: Kind, title: String): String? {
        if (state.value.any { it.target == target && it.kind == kind && it.state != JobState.ERROR })
            return "すでに追加中です"
        if (target is Target.Video && library.find(keyOf(kind, target.id)) != null) return "すでに保存されています"
        state.update { list -> list.filterNot { it.target == target && it.kind == kind } + Job(target, kind, title) }
        return null
    }

    fun cancel(job: Job) {
        state.update { list -> list.filter { it.key != job.key } }
        YoutubeDL.getInstance().destroyProcessById(job.key)
    }

    fun retry(job: Job) {
        change(job.key) { it.copy(state = JobState.WAIT, status = "順番待ち", progress = null) }
        start()
    }

    private fun start() =
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))

    private fun change(key: String, f: (Job) -> Job) =
        state.update { list -> list.map { if (it.key == key) f(it) else it } }

    private fun alive(key: String) = state.value.any { it.key == key }

    /** 待ちがなくなるまで1件ずつ処理する。 */
    fun runAll() {
        if (!cleaned) { tmp.deleteRecursively(); cleaned = true }
        while (true) {
            val job = state.value.firstOrNull { it.state == JobState.WAIT } ?: return
            change(job.key) { it.copy(state = JobState.RUN, status = "準備中") }
            try {
                prepare()
                try {
                    process(job)
                } catch (e: Exception) {
                    // YouTube側の変更が原因なら、部品の更新で直ることが多い
                    if (e is UserError || !alive(job.key) || !updateEngine(minAgeMs = 3_600_000)) throw e
                    process(job)
                }
                state.update { list -> list.filter { it.key != job.key } }
            } catch (e: Exception) {
                Log.w("Downloads", "保存に失敗: ${job.target}", e)
                val text = if (e is UserError) e.message!! else explain(e.message)
                change(job.key) { it.copy(state = JobState.ERROR, status = text, progress = null) }
            } finally {
                File(tmp, job.key).deleteRecursively()
            }
        }
    }

    private fun prepare() {
        YoutubeDL.getInstance().init(context)
        FFmpeg.getInstance().init(context)
        updateEngine(minAgeMs = 3 * 86_400_000L)
    }

    /** 前回の確認から[minAgeMs]以上たっていれば更新を確認し、新しくなったらtrue。 */
    private fun updateEngine(minAgeMs: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("updated", 0) < minAgeMs) return false
        return try {
            val r = YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            prefs.edit { putLong("updated", now) }
            r == YoutubeDL.UpdateStatus.DONE
        } catch (e: Exception) {
            Log.w("Downloads", "更新を確認できません", e)
            false
        }
    }

    private fun process(job: Job) = when (val t = job.target) {
        is Target.Playlist -> playlist(job, t.id)
        is Target.Video -> video(job, t.id)
    }

    private fun playlist(job: Job, id: String) {
        val req = YoutubeDLRequest("https://www.youtube.com/playlist?list=$id")
            .addOption("--flat-playlist").addOption("--print", "%(id)s\t%(title)s")
        val out = YoutubeDL.getInstance().execute(req, job.key, false, null).out
        if (!alive(job.key)) return
        val found = out.lines().map { it.split("\t", limit = 2) }.filter { it.size == 2 && isVideoId(it[0]) }
        if (found.isEmpty()) throw UserError("再生リストに保存できる動画がありません")
        found.forEach { (vid, title) -> enqueue(Target.Video(vid), job.kind, title) }
    }

    private fun video(job: Job, id: String) {
        val dir = File(tmp, job.key).apply { deleteRecursively(); mkdirs() }
        val req = YoutubeDLRequest("https://www.youtube.com/watch?v=$id")
            .addOption("--no-playlist").addOption("--no-mtime")
            .addOption("--match-filters", "!is_live")
            .addOption("--retries", 3).addOption("--socket-timeout", 20)
            .addOption("--write-info-json").addOption("--write-thumbnail")
            // 再エンコードせず、スマホで再生しやすい形式を優先する
            .addOption("-f", when (job.kind) {
                Kind.AUDIO -> "bestaudio[ext=m4a]/bestaudio/best"
                Kind.VIDEO -> "bv*[vcodec^=avc1]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"
            })
            .addOption("--merge-output-format", "mp4/mkv")
            .addOption("-o", "${dir.path}/%(id)s.%(ext)s")
        val infoFile = File(dir, "$id.info.json")
        var info: JSONObject? = null
        YoutubeDL.getInstance().execute(req, job.key, false) { percent, _, _ ->
            if (info == null && infoFile.exists())
                info = runCatching { JSONObject(infoFile.readText()) }.getOrNull()
            val p = percent.toInt().takeIf { it in 0..100 }
            change(job.key) {
                it.copy(title = info?.optString("title")?.ifEmpty { null } ?: it.title, progress = p,
                    status = if (p == null) "準備中" else if (p == 100) "仕上げ中" else "保存中 $p%")
            }
        }
        if (!alive(job.key)) return
        val files = dir.listFiles().orEmpty()
        val thumb = files.firstOrNull { it.extension in setOf("jpg", "webp", "png") }
        val media = files.firstOrNull { it.extension in setOf("m4a", "mp4", "mkv", "webm", "opus", "mp3") }
            ?: throw UserError("配信中の動画は、終了してから保存してください")
        val item = library.add(id, job.kind, info ?: JSONObject(infoFile.readText()), media, thumb)
        if (exporter.auto.value) {
            change(job.key) { it.copy(status = if (job.kind == Kind.VIDEO) "ギャラリーに保存中" else "「ダウンロード」に保存中", progress = null) }
            exporter.run(item)
        }
    }
}
