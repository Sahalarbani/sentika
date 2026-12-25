package id.sentika.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import io.github.jwdeveloper.tiktok.api.live.LiveClient
import io.github.jwdeveloper.tiktok.client.TikTokLive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Duration

private const val TAG = "SentikaReader"

enum class ReaderStatus { MATI, MENGHUBUNGKAN, TERHUBUNG, TIDAK_LIVE, ERROR }

data class ReaderComment(val sender: String, val text: String, val atMs: Long)

/** Keadaan Baca Komentar Live yang dibaca UI. Satu sumber kebenaran. */
object ReaderState {
    private val _status = MutableStateFlow(ReaderStatus.MATI)
    val status: StateFlow<ReaderStatus> = _status

    private val _statusText = MutableStateFlow("Belum terhubung")
    val statusText: StateFlow<String> = _statusText

    private val _comments = MutableStateFlow<List<ReaderComment>>(emptyList())
    val comments: StateFlow<List<ReaderComment>> = _comments

    private val _queueSize = MutableStateFlow(0)
    val queueSize: StateFlow<Int> = _queueSize

    private val _dropped = MutableStateFlow(0L)
    val dropped: StateFlow<Long> = _dropped

    private val _ttsReady = MutableStateFlow(false)
    val ttsReady: StateFlow<Boolean> = _ttsReady

    /** Catatan mode suara terakhir (online jalan / fallback offline). */
    private val _voiceStatus = MutableStateFlow("")
    val voiceStatus: StateFlow<String> = _voiceStatus

    fun setStatus(status: ReaderStatus, text: String) {
        _status.value = status
        _statusText.value = text
    }

    fun addComment(comment: ReaderComment) {
        _comments.value = (listOf(comment) + _comments.value).take(30)
    }

    fun setQueue(size: Int, dropped: Long) {
        _queueSize.value = size
        _dropped.value = dropped
    }

    fun setTtsReady(v: Boolean) { _ttsReady.value = v }

    fun setVoiceStatus(text: String) { _voiceStatus.value = text }
}

/**
 * Foreground service Baca Komentar Live: koneksi TikTokLiveJava
 * (library tidak resmi hasil reverse engineering; TikTok bisa mengubah
 * protokolnya kapan saja), antrean baca terbatas, dan TTS offline
 * build-in. Jalan di background saat user pindah ke aplikasi live.
 */
class LiveReaderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var client: LiveClient? = null
    private var connectJob: Job? = null
    private var speechJob: Job? = null
    private val queue = SpeechQueue(maxSize = 3, maxAgeMs = 10_000L)
    @Volatile private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopReader()
                return START_NOT_STICKY
            }
            ACTION_TEST_VOICE -> {
                startForegroundWithNotification("Menyiapkan suara")
                speakTest()
                return START_STICKY
            }
            else -> {
                val username = TikTokUsername.normalize(
                    intent?.getStringExtra(EXTRA_USERNAME).orEmpty()
                )
                if (username.isEmpty()) {
                    ReaderState.setStatus(ReaderStatus.ERROR, "Username TikTok kosong")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification("Menghubungkan ke @$username")
                connect(username)
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        stopping = true
        runCatching { client?.disconnect() }
        client = null
        scope.cancel()
        ReaderState.setStatus(ReaderStatus.MATI, "Belum terhubung")
        super.onDestroy()
    }

    private fun stopReader() {
        stopping = true
        runCatching { client?.disconnect() }
        client = null
        connectJob?.cancel()
        speechJob?.cancel()
        queue.clear()
        ReaderState.setQueue(0, queue.droppedCount)
        ReaderState.setStatus(ReaderStatus.MATI, "Belum terhubung")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Callback event datang dari thread library. Error apa pun di badan
     * callback (termasuk Error linkage library) dicatat dan ditelan di
     * sini supaya tidak pernah membunuh aplikasi.
     */
    private inline fun guardCallback(name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            Log.e(TAG, "callback $name gagal", e)
        }
    }

    private fun connect(username: String) {
        stopping = false
        connectJob?.cancel()
        speechJob?.cancel()
        queue.clear()
        ReaderState.setStatus(ReaderStatus.MENGHUBUNGKAN, "Menghubungkan ke @$username")
        startSpeechWorker()
        connectJob = scope.launch(Dispatchers.IO) {
            // Muat model suara dulu supaya komentar pertama tidak menunggu.
            runCatching { ttsEngine().ensureLoaded(SettingsStore.load(this@LiveReaderService).voice) }
                .onSuccess { ReaderState.setTtsReady(true) }
                .onFailure {
                    Log.e(TAG, "model suara gagal dimuat", it)
                    ReaderState.setStatus(
                        ReaderStatus.ERROR,
                        "Model suara gagal dimuat: ${it.message}",
                    )
                }
            var attempt = 0
            while (isActive && !stopping) {
                attempt++
                try {
                    // Probe ala tiktok-live-connector (Node, jalur yang
                    // terbukti di web lama user): jangan percaya
                    // user.status=4 sendirian. False offline terbukti
                    // 2026-12-26: host ceeeece_nb sedang live, library
                    // melempar OfflineHostException. Gerbang offline
                    // internal library dinonaktifkan saat patch jar;
                    // keputusan di sini dari room/info + check_alive.
                    val probe = probeLive(username)
                    Log.i(TAG, "probe @$username ${LiveProbeLogic.detail(probe)}")
                    when (LiveProbeLogic.decide(probe)) {
                        LiveProbeDecision.OFFLINE -> {
                            ReaderState.setStatus(
                                ReaderStatus.TIDAK_LIVE,
                                "@$username terdeteksi tidak live oleh TikTok. " +
                                    "Bila di aplikasi TikTok host sedang live, " +
                                    "kirim screenshot status ini.\n" +
                                    "Detail: ${LiveProbeLogic.detail(probe)}",
                            )
                            break
                        }
                        LiveProbeDecision.NOT_FOUND -> {
                            ReaderState.setStatus(
                                ReaderStatus.ERROR,
                                "Username @$username tidak ditemukan di TikTok. " +
                                    "Periksa ejaannya.\n" +
                                    "Detail: ${LiveProbeLogic.detail(probe)}",
                            )
                            break
                        }
                        LiveProbeDecision.PARAMS_ERROR -> {
                            ReaderState.setStatus(
                                ReaderStatus.ERROR,
                                "TikTok menolak parameter permintaan data live " +
                                    "(params_error). Ini bukan username salah.\n" +
                                    "Detail: ${LiveProbeLogic.detail(probe)}",
                            )
                            break
                        }
                        LiveProbeDecision.CONNECT -> {
                            if (probe.userStatus == 4) {
                                Log.w(
                                    TAG,
                                    "false-offline dilewati: user.status=4 tapi " +
                                        LiveProbeLogic.detail(probe),
                                )
                            }
                        }
                    }
                    val liveClient = TikTokLive.newClient(username)
                        .configure { cfg ->
                            cfg.setRetryOnConnectionFailure(false)
                            cfg.setPrintToConsole(false)
                            // Gift list kosong di sebagian region membuat
                            // library gagal sebelum connect (issue upstream).
                            cfg.setFetchGifts(false)
                            cfg.httpSettings.timeout = Duration.ofSeconds(15)
                            // Terbukti uji 2026-12-26: version_code=180800
                            // bawaan library membuat webcast/room/info
                            // membalas HTTP 200 badan kosong ->
                            // "JsonObject not found in LiveData.Response".
                            @Suppress("UNCHECKED_CAST")
                            TikTokHttpParams.fix(
                                cfg.httpSettings.params as MutableMap<String, Any>
                            )
                            val apiKey = SettingsStore.load(this@LiveReaderService)
                                .eulerApiKey.trim()
                            if (apiKey.isNotEmpty()) cfg.setApiKey(apiKey)
                        }
                        .onConnected { _, _ -> guardCallback("onConnected") {
                            Log.i(TAG, "terhubung ke @$username")
                            ReaderState.setStatus(
                                ReaderStatus.TERHUBUNG,
                                "Terhubung ke live @$username",
                            )
                            updateNotification("Membaca komentar @$username")
                        } }
                        .onComment { _, event -> guardCallback("onComment") {
                            val sender = event.user?.profileName
                                ?.takeIf { it.isNotBlank() }
                                ?: event.user?.name.orEmpty()
                            ReaderState.addComment(
                                ReaderComment(sender, event.text.orEmpty(), System.currentTimeMillis())
                            )
                            val current = SettingsStore.load(this@LiveReaderService)
                            CommentText.spokenComment(sender, event.text.orEmpty(), current.readSenderName)
                                ?.let { offerSpeech(it) }
                        } }
                        .onGift { _, event -> guardCallback("onGift") {
                            val current = SettingsStore.load(this@LiveReaderService)
                            if (current.announceGift) {
                                val sender = event.user?.profileName
                                    ?.takeIf { it.isNotBlank() }
                                    ?: event.user?.name.orEmpty()
                                CommentText.spokenGift(sender, event.gift?.name.orEmpty(), event.combo)
                                    ?.let { offerSpeech(it) }
                            }
                        } }
                        .onFollow { _, event -> guardCallback("onFollow") {
                            val current = SettingsStore.load(this@LiveReaderService)
                            if (current.announceFollow) {
                                val sender = event.user?.profileName
                                    ?.takeIf { it.isNotBlank() }
                                    ?: event.user?.name.orEmpty()
                                CommentText.spokenFollow(sender)?.let { offerSpeech(it) }
                            }
                        } }
                        .onLiveEnded { _, _ -> guardCallback("onLiveEnded") {
                            ReaderState.setStatus(
                                ReaderStatus.TIDAK_LIVE,
                                "Live @$username sudah selesai",
                            )
                        } }
                        .onError { _, event -> guardCallback("onError") {
                            Log.e(TAG, "error TikTokLiveJava", event.exception)
                        } }
                        .onDisconnected { _, event -> guardCallback("onDisconnected") {
                            Log.i(TAG, "terputus code=${event.code} reason=${event.reason}")
                            if (!stopping &&
                                ReaderState.status.value == ReaderStatus.TERHUBUNG
                            ) {
                                ReaderState.setStatus(
                                    ReaderStatus.ERROR,
                                    "Koneksi terputus (${event.reason})",
                                )
                            }
                        } }
                        .build()
                    client = liveClient
                    // buildAndConnect/connect memblokir thread ini selama
                    // proses koneksi; event datang dari thread websocket.
                    liveClient.connect()
                    // connect() kembali setelah websocket terbuka; tunggu
                    // sampai user berhenti atau koneksi putus sendiri.
                    while (isActive && !stopping &&
                        ReaderState.status.value != ReaderStatus.ERROR &&
                        ReaderState.status.value != ReaderStatus.TIDAK_LIVE
                    ) {
                        delay(1000L)
                    }
                    runCatching { liveClient.disconnect() }
                    if (stopping) break
                    if (ReaderState.status.value == ReaderStatus.TIDAK_LIVE) break
                    throw IllegalStateException("Koneksi live terputus")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Throwable, bukan Exception: kegagalan library bisa
                    // berupa Error (IncompatibleClassChangeError di v1.1.0
                    // lolos dari catch Exception dan app crash). Kegagalan
                    // library harus jadi status error, tidak pernah crash.
                    if (stopping) break
                    Log.e(TAG, "koneksi gagal percobaan $attempt", e)
                    val failure = ConnectErrorMapper.map(e, username)
                    Log.e(TAG, "pemetaan error ${failure.kind}: ${failure.detail}")
                    if (!failure.retryable) {
                        // Offline/tidak ditemukan/params_error: jangan
                        // retry membabi buta (log HP 2026-12-26 berulang).
                        ReaderState.setStatus(
                            if (failure.kind == ConnectFailureKind.TIDAK_LIVE) {
                                ReaderStatus.TIDAK_LIVE
                            } else {
                                ReaderStatus.ERROR
                            },
                            failure.message,
                        )
                        break
                    }
                    if (attempt >= MAX_ATTEMPTS) {
                        ReaderState.setStatus(ReaderStatus.ERROR, failure.message)
                        break
                    }
                    ReaderState.setStatus(
                        ReaderStatus.MENGHUBUNGKAN,
                        "${failure.message} Mencoba lagi (${attempt + 1}/$MAX_ATTEMPTS)",
                    )
                    delay(RETRY_DELAY_MS)
                }
            }
            if (!stopping &&
                ReaderState.status.value != ReaderStatus.TERHUBUNG
            ) {
                updateNotification(ReaderState.statusText.value)
            }
        }
    }

    /**
     * Probe HTTP biasa (tanpa library): api-live/user/room untuk
     * room_id + user.status; bila status 4, silang-cek webcast
     * room/info dan room/check_alive. Kegagalan jaringan di probe
     * pertama dilempar apa adanya supaya dipetakan jadi timeout/
     * jaringan, bukan offline. Kegagalan silang-cek dicatat dan
     * diperlakukan tidak diketahui.
     */
    private fun probeLive(username: String): LiveProbe {
        val userJson = httpGetJson(
            "https://www.tiktok.com/api-live/user/room" +
                "?aid=1988&app_language=en-US&app_name=tiktok_web" +
                "&device_platform=web&from_page=user&live_id=12" +
                "&sourceType=54&uniqueId=" + URLEncoder.encode(username, "UTF-8")
        )
        val message = userJson.optString("message").ifBlank { null }
        val data = userJson.optJSONObject("data")
        val user = data?.optJSONObject("user")
        val userStatus = user?.takeIf { it.has("status") }?.optInt("status")
        val roomId = user?.optString("roomId")?.ifBlank { null }
        Log.i(
            TAG,
            "api-live/user/room @$username message=$message " +
                "user.status=$userStatus roomId=$roomId " +
                "liveRoom.status=${data?.optJSONObject("liveRoom")?.optInt("status")}",
        )
        if (userStatus != 4 || roomId.isNullOrBlank()) {
            return LiveProbe(userStatus, null, null, roomId, message)
        }
        var roomStatus: Int? = null
        var alive: Boolean? = null
        runCatching {
            val info = httpGetJson(
                "https://webcast.tiktok.com/webcast/room/info/" +
                    "?aid=1988&room_id=" + URLEncoder.encode(roomId, "UTF-8")
            )
            roomStatus = info.optJSONObject("data")
                ?.takeIf { it.has("status") }?.optInt("status")
            Log.i(TAG, "room/info roomId=$roomId status=$roomStatus")
        }.onFailure { Log.w(TAG, "room/info gagal dicek", it) }
        runCatching {
            val check = httpGetJson(
                "https://webcast.tiktok.com/webcast/room/check_alive/" +
                    "?aid=1988&room_ids=" + URLEncoder.encode(roomId, "UTF-8")
            )
            alive = check.optJSONArray("data")?.optJSONObject(0)
                ?.takeIf { it.has("alive") }?.optBoolean("alive")
            Log.i(TAG, "check_alive roomId=$roomId alive=$alive")
        }.onFailure { Log.w(TAG, "check_alive gagal dicek", it) }
        return LiveProbe(userStatus, roomStatus, alive, roomId, message)
    }

    private fun httpGetJson(url: String): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/106.0.0.0 Safari/537.36",
        )
        connection.setRequestProperty("Referer", "https://www.tiktok.com/")
        connection.setRequestProperty(
            "Accept", "text/html,application/json,application/protobuf"
        )
        try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream
            else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            Log.i(TAG, "GET ${url.substringBefore('?')} HTTP $code ${body.length} byte")
            check(code in 200..299) { "HTTP $code dari TikTok: ${body.take(200)}" }
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun offerSpeech(text: String) {
        synchronized(queue) {
            queue.offer(text)
            ReaderState.setQueue(queue.size, queue.droppedCount)
        }
    }

    /** Audio siap putar hasil sintesis (online MP3 / offline PCM). */
    private sealed interface PreparedSpeech {
        val offeredAtMs: Long
        class Mp3(val bytes: ByteArray, override val offeredAtMs: Long) : PreparedSpeech
        class Pcm(
            val samples: FloatArray,
            val sampleRate: Int,
            override val offeredAtMs: Long,
        ) : PreparedSpeech
    }

    /**
     * Sintesis satu bacaan sesuai mode terpilih. Online gagal/timeout/
     * tidak ada internet -> fallback Tutur offline + catatan status,
     * tidak pernah bisu. Panggil dari thread latar (IO).
     */
    private fun prepareSpeech(text: String, offeredAtMs: Long): PreparedSpeech {
        val settings = SettingsStore.load(this)
        val edgeVoice = settings.voice.edgeVoiceName
        if (edgeVoice != null) {
            try {
                val mp3 = EdgeTts.synthesize(edgeVoice, text)
                ReaderState.setVoiceStatus(
                    "Suara online ${settings.voice.label} berjalan"
                )
                return PreparedSpeech.Mp3(mp3, offeredAtMs)
            } catch (e: Throwable) {
                Log.w(TAG, "suara online gagal, fallback offline", e)
                ReaderState.setVoiceStatus(
                    "Suara online gagal (${e.message}), memakai suara " +
                        "offline cadangan. Periksa internet bila berulang."
                )
            }
        }
        val (samples, sampleRate) = ttsEngine().synthesize(
            text, settings.speechSpeed, settings.voice,
        )
        if (edgeVoice == null) {
            ReaderState.setVoiceStatus("Suara offline ${settings.voice.label}")
        }
        return PreparedSpeech.Pcm(samples, sampleRate, offeredAtMs)
    }

    private fun playPrepared(prepared: PreparedSpeech) {
        when (prepared) {
            is PreparedSpeech.Mp3 -> EdgeTts.playMp3(applicationContext, prepared.bytes)
            is PreparedSpeech.Pcm -> ttsEngine().playPcm(prepared.samples, prepared.sampleRate)
        }
    }

    private fun pollQueueItem(): Pair<String, Long>? = synchronized(queue) {
        val item = queue.pollItem()
        ReaderState.setQueue(queue.size, queue.droppedCount)
        item
    }

    /**
     * Worker baca dengan prefetch: sintesis komentar berikutnya
     * berjalan selagi yang sekarang diputar, supaya latensi jaringan
     * suara online tidak jadi jeda kosong. Antrean maks 3 + umur maks
     * 10 detik: yang basi dibuang, terbaru tidak tertahan yang lama.
     * Jeda antar komentar 250 ms, ujung bacaan tidak dipotong.
     */
    private fun startSpeechWorker() {
        speechJob?.cancel()
        speechJob = scope.launch(Dispatchers.Default) {
            var prefetched: Deferred<PreparedSpeech>? = null
            while (isActive && !stopping) {
                try {
                    val prepared: PreparedSpeech
                    val pending = prefetched
                    prefetched = null
                    if (pending != null) {
                        prepared = pending.await()
                    } else {
                        var item = pollQueueItem()
                        while (item == null && isActive && !stopping) {
                            delay(150L)
                            item = pollQueueItem()
                        }
                        if (item == null) break
                        prepared = withContext(Dispatchers.IO) {
                            prepareSpeech(item.first, item.second)
                        }
                    }
                    // Prefetch berikutnya sebelum memutar yang sekarang.
                    val nextItem = pollQueueItem()
                    if (nextItem != null) {
                        prefetched = async(Dispatchers.IO) {
                            prepareSpeech(nextItem.first, nextItem.second)
                        }
                    }
                    val ageMs = System.currentTimeMillis() - prepared.offeredAtMs
                    if (ageMs > queue.maxAgeMsValue) {
                        synchronized(queue) {
                            queue.noteDropped()
                            ReaderState.setQueue(queue.size, queue.droppedCount)
                        }
                        Log.i(TAG, "bacaan basi dibuang umur=${ageMs}ms")
                        continue
                    }
                    withContext(Dispatchers.IO) { playPrepared(prepared) }
                    ReaderState.setTtsReady(true)
                    delay(250L)
                } catch (e: CancellationException) {
                    prefetched?.cancel()
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "gagal membacakan komentar", e)
                    ReaderState.setVoiceStatus("Suara gagal: ${e.message}")
                    delay(1000L)
                }
            }
        }
    }

    private fun speakTest() {
        scope.launch(Dispatchers.IO) {
            try {
                ReaderState.setStatus(
                    ReaderState.status.value,
                    "Menyiapkan suara, tunggu sebentar",
                )
                // Tes memakai mode terpilih; online gagal -> fallback
                // offline dengan catatan status (prepareSpeech).
                val prepared = prepareSpeech(
                    "Halo, ini suara Sentika. Komentar live akan dibacakan seperti ini.",
                    System.currentTimeMillis(),
                )
                ReaderState.setTtsReady(true)
                playPrepared(prepared)
                if (ReaderState.status.value != ReaderStatus.TERHUBUNG) {
                    ReaderState.setStatus(ReaderStatus.MATI, "Suara siap, belum terhubung")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "tes suara gagal", e)
                ReaderState.setStatus(ReaderStatus.ERROR, "Tes suara gagal: ${e.message}")
            }
        }
    }

    private var engine: TtsEngine? = null
    private fun ttsEngine(): TtsEngine =
        engine ?: TtsEngine(applicationContext).also { engine = it }

    private fun startForegroundWithNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Baca Komentar Live",
                NotificationManager.IMPORTANCE_LOW,
            )
        )
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, LiveReaderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Sentika Baca Komentar")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, "Berhenti", stopIntent).build()
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "baca_komentar"
        private const val NOTIFICATION_ID = 2001
        private const val MAX_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 5000L
        const val ACTION_STOP = "id.sentika.app.reader.STOP"
        const val ACTION_TEST_VOICE = "id.sentika.app.reader.TEST_VOICE"
        const val EXTRA_USERNAME = "username"

        fun connect(context: Context, username: String) {
            val intent = Intent(context, LiveReaderService::class.java)
                .putExtra(EXTRA_USERNAME, username)
            context.startForegroundService(intent)
        }

        fun disconnect(context: Context) {
            val intent = Intent(context, LiveReaderService::class.java)
                .setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun testVoice(context: Context) {
            val intent = Intent(context, LiveReaderService::class.java)
                .setAction(ACTION_TEST_VOICE)
            context.startForegroundService(intent)
        }
    }
}
