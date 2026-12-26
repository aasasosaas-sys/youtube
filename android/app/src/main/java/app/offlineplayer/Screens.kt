package app.offlineplayer

import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFF6FD3AE), onPrimary = Color(0xFF08251B), background = Color(0xFF121715), surface = Color(0xFF121715),
        secondaryContainer = Color(0xFF1F3A30), surfaceContainer = Color(0xFF1B2220),
    ) else lightColorScheme(
        primary = Color(0xFF0B6B4F), background = Color(0xFFF2F4F1), surface = Color(0xFFF2F4F1),
        secondaryContainer = Color(0xFFDCEBE4), surfaceContainer = Color.White,
    )
    MaterialTheme(colors) { Surface(Modifier.fillMaxSize(), content = content) }
}

/** 再生中の状態を画面用に写したもの。 */
class Playing(val key: String?, val on: Boolean, val shuffle: Boolean, val repeat: Int, val speed: Float)

@Composable
private fun rememberPlaying(player: Player?): Playing {
    fun read() = Playing(player?.currentMediaItem?.mediaId, player?.isPlaying == true,
        player?.shuffleModeEnabled == true, player?.repeatMode ?: 0, player?.playbackParameters?.speed ?: 1f)
    var s by remember(player) { mutableStateOf(read()) }
    DisposableEffect(player) {
        val l = object : Player.Listener { override fun onEvents(p: Player, e: Player.Events) { s = read() } }
        player?.addListener(l)
        onDispose { player?.removeListener(l) }
    }
    return s
}

@Composable
fun MainScreen(app: App, player: Player?, shared: String?, onSharedDone: () -> Unit) {
    val items by app.library.items.collectAsState()
    val jobs by app.downloads.jobs.collectAsState()
    val exporting by app.exporter.busy.collectAsState()
    val auto by app.exporter.auto.collectAsState()
    val now = rememberPlaying(player)
    val current = items.firstOrNull { it.key == now.key }
    var full by rememberSaveable { mutableStateOf(false) }
    var url by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(Kind.AUDIO) }
    var query by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Item?>(null) }
    val focus = LocalFocusManager.current
    val shown = remember(items, query) {
        items.filter { "${it.title} ${it.channel}".contains(query.trim(), ignoreCase = true) }
    }
    fun save(text: String, k: Kind): Boolean { error = app.downloads.add(text, k); return error == null }
    fun submit() { focus.clearFocus(); if (save(url, kind)) url = "" }
    fun play(item: Item) {
        val p = player ?: return
        if (item.key != now.key) {
            p.setMediaItems(shown.map { MediaItem.Builder().setMediaId(it.key).build() },
                shown.indexOf(item), PlaybackService.resumeAt(app, item))
            p.prepare()
        } else if (p.playbackState == Player.STATE_ENDED) p.seekToDefaultPosition()
        p.play()
        if (item.kind == Kind.VIDEO) full = true
    }

    if (full && current != null && player != null) {
        BackHandler { full = false }
        PlayerScreen(app, player, current, now) { full = false }
    } else Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "form") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("オフライン再生", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("YouTubeのURL（再生リストも可）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(kind == Kind.AUDIO, { kind = Kind.AUDIO }, { Text("音声だけ") })
                        FilterChip(kind == Kind.VIDEO, { kind = Kind.VIDEO }, { Text("動画") })
                        Spacer(Modifier.weight(1f))
                        Button({ submit() }, enabled = url.isNotBlank()) { Text("保存") }
                    }
                    Row(Modifier.fillMaxWidth().toggleable(auto, role = Role.Switch, onValueChange = app.exporter::setAuto),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("ギャラリーにも保存（音声は「ダウンロード」へ）", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(auto, null)
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            items(jobs, key = { it.key }) { JobRow(it, app.downloads) }
            if (items.isNotEmpty()) item(key = "search") {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("保存済みを検索") })
            }
            items(shown, key = { it.key }) { ItemRow(app.library, it, it.key == now.key, it.key in exporting, { play(it) }, { app.exporter.start(it) }) { deleting = it } }
            if (shown.isEmpty()) item(key = "empty") {
                Text(if (items.isEmpty()) "まだ何も保存されていません。\nURLを貼るか、YouTubeの「共有」からこのアプリを選んでください。"
                    else "見つかりません", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (current != null && player != null) MiniPlayer(player, current, now) { full = true }
    }

    if (shared != null) AlertDialog(
        onDismissRequest = onSharedDone,
        title = { Text("どちらで保存しますか？") },
        text = { Text(shared, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        confirmButton = { TextButton({ full = false; save(shared, Kind.AUDIO); onSharedDone() }) { Text("音声だけ") } },
        dismissButton = { TextButton({ full = false; save(shared, Kind.VIDEO); onSharedDone() }) { Text("動画") } },
    )
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("削除しますか？") }, text = { Text(item.title) },
            confirmButton = {
                TextButton({
                    player?.let { p -> (p.mediaItemCount - 1 downTo 0).filter { p.getMediaItemAt(it).mediaId == item.key }.forEach(p::removeMediaItem) }
                    app.library.delete(item)
                    deleting = null
                }) { Text("削除") }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("やめる") } },
        )
    }
}

@Composable
private fun JobRow(job: Job, downloads: Downloads) {
    Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(job.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(job.status, style = MaterialTheme.typography.bodySmall,
                    color = if (job.state == JobState.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (job.state == JobState.RUN) {
                    val m = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    if (job.progress == null) LinearProgressIndicator(m) else LinearProgressIndicator({ job.progress / 100f }, m)
                }
            }
            if (job.state == JobState.ERROR) TextButton({ downloads.retry(job) }) { Text("再試行") }
            TextButton({ downloads.cancel(job) }) { Text(if (job.state == JobState.ERROR) "閉じる" else "中止") }
        }
    }
}

@Composable
private fun ItemRow(library: Library, item: Item, on: Boolean, exporting: Boolean, play: () -> Unit, export: () -> Unit, delete: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClickLabel = "再生", onClick = play).padding(start = 4.dp, top = 4.dp, end = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Thumb(library.thumb(item), Modifier.size(96.dp, 54.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium)
                Text(listOf(if (item.kind == Kind.AUDIO) "音声" else "動画", formatTime(item.durationSec * 1000),
                    "%.1fMB".format(item.size / 1048576f), item.channel).filter { it.isNotEmpty() }.joinToString(" ・ "),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(Modifier.align(Alignment.End)) {
            TextButton(export, enabled = !exporting) { Text(if (exporting) "保存中…" else if (item.kind == Kind.VIDEO) "ギャラリーに保存" else "ファイルとして保存") }
            TextButton(delete) { Text("削除") }
        }
    }
}

@Composable
private fun Thumb(file: File?, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            file?.let { BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap() }
        }
    }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun PlayButton(player: Player, on: Boolean, size: Int) =
    FilledIconButton({
        if (on) player.pause() else { if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(); player.play() }
    }, Modifier.size(size.dp)) {
        Icon(painterResource(if (on) R.drawable.ic_pause else R.drawable.ic_play), if (on) "一時停止" else "再生")
    }

@Composable
private fun MiniPlayer(player: Player, item: Item, now: Playing, open: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 8.dp) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = "プレーヤーを開く", onClick = open).padding(12.dp, 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            PlayButton(player, now.on, 44)
            IconButton({ player.seekToNext() }) { Icon(painterResource(R.drawable.ic_next), "次へ") }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerScreen(app: App, player: Player, item: Item, now: Playing, close: () -> Unit) {
    var pos by remember { mutableLongStateOf(player.currentPosition) }
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player) { while (true) { pos = player.currentPosition; delay(500) } }
    val length = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: (item.durationSec * 1000).coerceAtLeast(1)
    val video = item.kind == Kind.VIDEO
    val window = LocalActivity.current?.window
    // 動画を見ている間は画面を消さない
    DisposableEffect(video, now.on) {
        if (video && now.on) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val picture: @Composable (Modifier) -> Unit = { m ->
        if (video) AndroidView({ PlayerView(it).apply { useController = false } }, m,
            onRelease = { it.player = null }, update = { it.player = player })
        else Thumb(app.library.thumb(item), m)
    }
    val controls: @Composable (Modifier) -> Unit = { m ->
        Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(item.channel, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(drag ?: (pos.toFloat() / length).coerceIn(0f, 1f), { drag = it },
                onValueChangeFinished = { drag?.let { pos = (it * length).toLong(); player.seekTo(pos) }; drag = null })
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(formatTime(drag?.let { (it * length).toLong() } ?: pos)); Text(formatTime(length))
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                IconButton({ player.seekToPrevious() }) { Icon(painterResource(R.drawable.ic_prev), "前へ") }
                TextButton({ player.seekBack() }) { Text("-10秒") }
                PlayButton(player, now.on, 64)
                TextButton({ player.seekForward() }) { Text("+30秒") }
                IconButton({ player.seekToNext() }) { Icon(painterResource(R.drawable.ic_next), "次へ") }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                FilterChip(now.shuffle, { player.shuffleModeEnabled = !now.shuffle }, { Text("シャッフル") })
                FilterChip(now.repeat != Player.REPEAT_MODE_OFF, {
                    player.repeatMode = when (now.repeat) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                }, { Text(if (now.repeat == Player.REPEAT_MODE_ONE) "1件リピート" else "リピート") })
                val speeds = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)
                FilterChip(now.speed != 1f, {
                    player.playbackParameters = PlaybackParameters(speeds[(speeds.indexOf(now.speed) + 1) % speeds.size])
                }, { Text("${now.speed.toString().removeSuffix(".0")}倍") })
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        val back = @Composable { IconButton(close) { Icon(painterResource(R.drawable.ic_down), "一覧に戻る") } }
        if (maxWidth > maxHeight) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            back(); picture(Modifier.weight(1.3f).fillMaxHeight()); controls(Modifier.weight(1f).padding(12.dp))
        } else Column(Modifier.fillMaxSize()) {
            back(); picture(Modifier.fillMaxWidth().padding(16.dp).aspectRatio(16f / 9)); controls(Modifier.padding(16.dp))
        }
    }
}
