package id.sentika.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentReaderTest {
    @Test
    fun emojiSajaTidakDibaca() {
        assertFalse(CommentText.isReadable("🔥🔥🔥"))
        assertNull(CommentText.spokenComment("Budi", "😂😂", true))
    }

    @Test
    fun linkDanMentionDibuang() {
        assertEquals(
            "halo kak",
            CommentText.clean("halo @hostlive kak https://example.com/x"),
        )
    }

    @Test
    fun hurufBerulangDipangkas() {
        assertEquals("gasss kak", CommentText.clean("gassssss kak"))
    }

    @Test
    fun komentarPanjangDipotong() {
        val long = "kata ".repeat(80).trim()
        val spoken = CommentText.spokenComment("Budi", long, false)
        assertTrue(spoken != null && spoken.length <= 180)
    }

    @Test
    fun namaPengirimOpsional() {
        assertEquals(
            "Budi: halo kak",
            CommentText.spokenComment("Budi", "halo kak", true),
        )
        assertEquals(
            "halo kak",
            CommentText.spokenComment("Budi", "halo kak", false),
        )
    }

    @Test
    fun hadiahDanFollow() {
        assertEquals(
            "Budi mengirim hadiah Mawar 3 kali",
            CommentText.spokenGift("Budi", "Mawar", 3),
        )
        assertEquals("Budi mengikuti live ini", CommentText.spokenFollow("Budi"))
    }

    @Test
    fun antreanTerbatasBuangTerlama() {
        val queue = SpeechQueue(maxSize = 3)
        assertTrue(queue.offer("satu"))
        assertTrue(queue.offer("dua"))
        assertTrue(queue.offer("tiga"))
        assertTrue(queue.offer("empat"))
        assertEquals(1L, queue.droppedCount)
        assertEquals("dua", queue.poll())
        assertEquals("tiga", queue.poll())
        assertEquals("empat", queue.poll())
        assertNull(queue.poll())
    }

    @Test
    fun spamBerulangTidakMasukDuaKali() {
        val queue = SpeechQueue()
        assertTrue(queue.offer("halo"))
        assertFalse(queue.offer("halo"))
        assertEquals(1, queue.size)
    }
}
