package app.offlineplayer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Kind { AUDIO, VIDEO }

data class Item(
    val id: String, val kind: Kind, val title: String, val channel: String,
    val durationSec: Long, val size: Long, val added: Long, val file: String, val thumb: String?,
) {
    val key get() = keyOf(kind, id)
}

fun keyOf(kind: Kind, id: String) = "${kind.name}-$id"

/** 保存済みの一覧。ファイル本体はアプリ専用の領域に置く。 */
class Library(private val base: File) {
    private val index = File(base, "library.json")
    private val state = MutableStateFlow(load())
    val items: StateFlow<List<Item>> = state

    fun file(item: Item) = File(base, item.file)
    fun thumb(item: Item) = item.thumb?.let { File(base, it) }
    fun find(key: String) = state.value.firstOrNull { it.key == key }

    /** 取得し終えたファイルを移して登録する。 */
    @Synchronized
    fun add(id: String, kind: Kind, info: JSONObject, media: File, thumb: File?): Item {
        val key = keyOf(kind, id)
        fun move(from: File, name: String): String {
            val to = File(base, "media/$name")
            to.parentFile!!.mkdirs()
            if (!from.renameTo(to)) { from.copyTo(to, overwrite = true); from.delete() }
            return "media/$name"
        }
        val size = media.length()
        val item = Item(
            id, kind, info.optString("title").ifEmpty { id },
            info.optString("channel").ifEmpty { info.optString("uploader") },
            info.optDouble("duration", 0.0).let { if (it.isNaN()) 0 else it.toLong() },
            size, System.currentTimeMillis(),
            move(media, "$key.${media.extension}"), thumb?.let { move(it, "$key.thumb") },
        )
        save(listOf(item) + state.value.filter { it.key != key })
        return item
    }

    @Synchronized
    fun delete(item: Item) {
        save(state.value.filter { it.key != item.key })
        file(item).delete()
        thumb(item)?.delete()
    }

    private fun save(items: List<Item>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().put("id", it.id).put("kind", it.kind.name).put("title", it.title)
                .put("channel", it.channel).put("duration", it.durationSec).put("size", it.size)
                .put("added", it.added).put("file", it.file).put("thumb", it.thumb ?: ""))
        }
        base.mkdirs()
        val tmp = File(base, "library.tmp")
        tmp.writeText(arr.toString())
        check(tmp.renameTo(index)) { "一覧を保存できません" }
        state.value = items
    }

    private fun load(): List<Item> {
        if (!index.exists()) return emptyList()
        val arr = JSONArray(index.readText())
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Item(it.getString("id"), Kind.valueOf(it.getString("kind")), it.getString("title"),
                it.getString("channel"), it.getLong("duration"), it.getLong("size"), it.getLong("added"),
                it.getString("file"), it.getString("thumb").ifEmpty { null })
        }.filter { file(it).isFile }
    }
}
