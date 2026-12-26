package app.offlineplayer

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LogicTest {
    @get:Rule val dir = TemporaryFolder()
    private val id = "jNQXAC9IVRw"

    @Test fun findsVideo() {
        listOf("https://www.youtube.com/watch?v=$id&list=PLabc", "youtu.be/$id?si=x", "https://youtube.com/shorts/$id?feature=share",
            "この動画すごい https://youtu.be/$id", " https://music.youtube.com/watch?si=a&v=$id\n").forEach {
            assertEquals(it, Target.Video(id), parseTarget(it))
        }
        assertEquals(Target.Playlist("PL-1"), parseTarget("https://www.youtube.com/playlist?list=PL-1"))
    }

    @Test fun rejectsOthers() {
        listOf("", "こんにちは", "file:///etc/passwd", "https://evil.com/watch?v=$id", "https://youtube.com.evil.com/watch?v=$id",
            "https://www.youtube.com/", "https://www.youtube.com/watch?v=../../x", "http://[x").forEach {
            assertNull(it, parseTarget(it))
        }
    }

    @Test fun libraryKeepsItemsAfterRestart() {
        val base = File(dir.root, "lib")
        val lib = Library(base)
        val media = dir.newFile("a.m4a").apply { writeText("data") }
        lib.add(id, Kind.AUDIO, JSONObject("""{"title":"曲/1","uploader":"ch","duration":61.5}"""), media, dir.newFile("a.webp"))
        val item = Library(base).items.value.single()
        assertEquals(listOf("曲/1", "ch", 61L, 4L), listOf(item.title, item.channel, item.durationSec, item.size))
        assertEquals("data", lib.file(item).readText())
        assertFalse(media.exists())
        lib.delete(item)
        assertFalse(lib.file(item).exists())
        assertTrue(Library(base).items.value.isEmpty())
    }

    @Test fun exportNames() {
        assertEquals("【試験】会場_筆記音_ _b_.mp4", exportName("【試験】会場/筆記音? <b>", "mp4"))
        assertEquals("video.m4a", exportName(" .. ", "m4a"))
        assertEquals("video.m4a", exportName("", "m4a"))
        val long = exportName("あ😀".repeat(200), "mp4")
        assertTrue(long.toByteArray().size <= 204)
        assertFalse(long.contains("\uFFFD") || long.contains("?"))
    }

    @Test fun messages() {
        assertTrue(explain("ERROR: Sign in to confirm you’re not a bot").contains("制限"))
        assertEquals("[x] odd", explain("WARNING: a\nERROR: [x] odd"))
        assertEquals("1:01:01", formatTime(3_661_000))
        assertEquals("0:05", formatTime(5_000))
    }
}
