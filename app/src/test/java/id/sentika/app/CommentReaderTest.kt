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

class UsernameDanErrorTest {
    @Test
    fun normalisasiUsername() {
        assertEquals("ceeeece_nb", TikTokUsername.normalize("ceeeece_nb"))
        assertEquals("ceeeece_nb", TikTokUsername.normalize(" @ceeeece_nb "))
        assertEquals(
            "ceeeece_nb",
            TikTokUsername.normalize("https://www.tiktok.com/@ceeeece_nb/live?x=1"),
        )
        assertEquals(
            "ceeeece_nb",
            TikTokUsername.normalize("https://www.tiktok.com/@ceeeece_nb"),
        )
    }

    @Test
    fun offlineTidakDiRetryDanBukanTidakDitemukan() {
        val failure = ConnectErrorMapper.map(
            listOf(
                "io.github.jwdeveloper.tiktok.api.exceptions.TikTokLiveOfflineHostException",
            ),
            listOf("User is offline: ceeeece_nb"),
            "ceeeece_nb",
        )
        assertEquals(ConnectFailureKind.TIDAK_LIVE, failure.kind)
        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("tidak live"))
    }

    @Test
    fun timeoutJaringanBukanUsernameSalah() {
        // Bukti log HP 2026-12-26: RequestException disebabkan
        // httpcompat HttpConnectTimeoutException.
        val failure = ConnectErrorMapper.map(
            listOf(
                "io.github.jwdeveloper.tiktok.api.exceptions.TikTokLiveRequestException",
                "id.sentika.httpcompat.HttpConnectTimeoutException",
            ),
            listOf("Unable to get information's about user", "timeout: timeout"),
            "ceeeece_nb",
        )
        assertEquals(ConnectFailureKind.JARINGAN, failure.kind)
        assertTrue(failure.retryable)
        assertTrue(failure.message.contains("timeout"))
    }

    @Test
    fun dnsBukanUsernameTidakDitemukan() {
        val failure = ConnectErrorMapper.map(
            listOf("java.net.UnknownHostException"),
            listOf("Unable to resolve host www.tiktok.com"),
            "ceeeece_nb",
        )
        assertEquals(ConnectFailureKind.JARINGAN, failure.kind)
    }

    @Test
    fun unknownHostLibraryTidakKlaimPasti() {
        val failure = ConnectErrorMapper.map(
            listOf(
                "io.github.jwdeveloper.tiktok.api.exceptions.TikTokLiveUnknownHostException",
            ),
            listOf("User not found: ceeeece_nb"),
            "ceeeece_nb",
        )
        assertEquals(ConnectFailureKind.TIDAK_DITEMUKAN, failure.kind)
        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("Detail:"))
    }

    @Test
    fun probeFalseOfflineTetapConnect() {
        // user.status=4 tapi room/info bilang live: jangan ditolak.
        assertEquals(
            LiveProbeDecision.CONNECT,
            LiveProbeLogic.decide(LiveProbe(4, 2, null, "123", "")),
        )
        assertEquals(
            LiveProbeDecision.CONNECT,
            LiveProbeLogic.decide(LiveProbe(4, 4, true, "123", "")),
        )
        assertEquals(
            LiveProbeDecision.OFFLINE,
            LiveProbeLogic.decide(LiveProbe(4, 4, false, "123", "")),
        )
        assertEquals(
            LiveProbeDecision.NOT_FOUND,
            LiveProbeLogic.decide(LiveProbe(null, null, null, null, "user_not_found")),
        )
        assertEquals(
            LiveProbeDecision.PARAMS_ERROR,
            LiveProbeLogic.decide(LiveProbe(null, null, null, null, "params_error")),
        )
    }

    @Test
    fun suaraDefaultPilihanD() {
        assertEquals(VoiceChoice.TUTUR_PEREMPUAN_3, VoiceChoice.DEFAULT)
        assertEquals(2, VoiceChoice.DEFAULT.sid)
        assertEquals(
            VoiceChoice.SUPERTONIC_LAKI_LAKI,
            VoiceChoice.fromId("supertonic-m1"),
        )
        assertEquals(VoiceChoice.DEFAULT, VoiceChoice.fromId("tidak-ada"))
    }

    @Test
    fun versionCodeLamaDibuangDariParameterHttp() {
        // Bukti uji 2026-12-26: version_code=180800 membuat
        // webcast/room/info membalas HTTP 200 badan kosong.
        val params = mutableMapOf<String, Any>(
            "aid" to 1988, "version_code" to 180800, "room_id" to "123",
        )
        TikTokHttpParams.fix(params)
        assertFalse(params.containsKey("version_code"))
        assertEquals(1988, params["aid"])
        assertEquals("123", params["room_id"])
    }

    @Test
    fun signingAnonimDitolakTidakDiRetry() {
        val failure = ConnectErrorMapper.map(
            listOf(
                "io.github.jwdeveloper.tiktok.api.exceptions.TikTokSignServerException",
            ),
            listOf(
                "Anonymous access is not available from your network. " +
                    "Create a free API key at https://www.eulerstream.com",
            ),
            "asyaasyaa845",
        )
        assertEquals(ConnectFailureKind.SIGNING, failure.kind)
        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("API key EulerStream"))
    }
}
