package app.offlineplayer

/** そのまま画面に出してよいエラー。 */
class UserError(message: String) : Exception(message)

/** yt-dlpのエラーを、次に何をすればよいか分かる文にする。 */
fun explain(raw: String?): String {
    val s = raw.orEmpty()
    val low = s.lowercase()
    fun has(vararg keys: String) = keys.any { it in low }
    return when {
        has("private video") -> "非公開の動画なので保存できません"
        has("not a bot") -> "YouTubeに一時的に制限されています。時間をおいて試してください"
        has("confirm your age", "age-restricted") -> "年齢制限のある動画は保存できません"
        has("members-only", "join this channel") -> "メンバー限定の動画は保存できません"
        has("video unavailable", "not available", "has been removed") -> "この動画は公開されていないか、削除されています"
        has("drm") -> "コピー保護された動画は保存できません"
        has("no space left") -> "スマホの空き容量が足りません"
        has("live event will begin", "premieres in") -> "配信前の動画は、終了してから保存してください"
        has("timed out", "resolve", "unable to connect", "unreachable", "connection", "403") ->
            "通信に失敗しました。接続を確認して再試行してください"
        else -> s.lines().lastOrNull { it.startsWith("ERROR") }?.removePrefix("ERROR: ")?.take(200)
            ?: "保存に失敗しました"
    }
}

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
