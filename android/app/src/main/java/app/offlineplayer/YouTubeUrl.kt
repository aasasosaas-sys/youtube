package app.offlineplayer

import java.net.URI

/** 貼られたURLや共有された文章から、YouTubeの動画か再生リストを見つける。 */
sealed interface Target {
    data class Video(val id: String) : Target
    data class Playlist(val id: String) : Target
}

private val HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")
private val VIDEO_ID = Regex("[\\w-]{11}")
private val PLAYLIST_ID = Regex("[\\w-]{2,}")

fun isVideoId(s: String) = VIDEO_ID.matches(s)

fun parseTarget(text: String): Target? =
    text.split(Regex("\\s+")).filter { it.isNotEmpty() }.firstNotNullOfOrNull(::parseOne)

private fun parseOne(word: String): Target? {
    val uri = runCatching { URI(if ("://" in word) word else "https://$word") }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val parts = uri.path.orEmpty().split("/").filter { it.isNotEmpty() }
    val first = parts.firstOrNull() ?: return null
    fun query(name: String) = uri.rawQuery.orEmpty().split("&")
        .firstOrNull { it.startsWith("$name=") }?.substringAfter("=")
    val video = when {
        host == "youtu.be" -> first
        host !in HOSTS -> return null
        first == "watch" -> query("v")
        first in setOf("shorts", "live", "embed") -> parts.getOrNull(1)
        first == "playlist" -> return query("list")?.takeIf(PLAYLIST_ID::matches)?.let(Target::Playlist)
        else -> null
    }
    return video?.takeIf(::isVideoId)?.let(Target::Video)
}
