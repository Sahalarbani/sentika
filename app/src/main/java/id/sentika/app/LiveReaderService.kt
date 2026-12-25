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
    private val queue = SpeechQueue(maxSize = 8)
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
                val username = intent?.getStringExtra(EXTRA_USERNAME)
                    ?.trim()?.removePrefix("@").orEmpty()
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
            runCatching { ttsEngine().ensureLoaded() }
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
                    val settings = SettingsStore.load(this@LiveReaderService)
                    val liveClient = TikTokLive.newClient(username)
                        .configure { cfg ->
                            cfg.setRetryOnConnectionFailure(false)
                            cfg.setPrintToConsole(false)
                            cfg.httpSettings.timeout = Duration.ofSeconds(15)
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
                    val message = humanError(e, username)
                    if (message.second) {
                        // Tidak live / tidak ditemukan: jangan retry membabi buta.
                        ReaderState.setStatus(ReaderStatus.TIDAK_LIVE, message.first)
                        break
                    }
                    if (attempt >= MAX_ATTEMPTS) {
                        ReaderState.setStatus(ReaderStatus.ERROR, message.first)
                        break
                    }
                    ReaderState.setStatus(
                        ReaderStatus.MENGHUBUNGKAN,
                        "${message.first} Mencoba lagi (${attempt + 1}/$MAX_ATTEMPTS)",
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

    /** Pesan manusiawi + true bila host tidak live/tidak ditemukan. */
    private fun humanError(e: Throwable, username: String): Pair<String, Boolean> {
        val name = e.javaClass.simpleName
        val msg = e.message.orEmpty()
        return when {
            name.contains("Offline") ->
                "@$username sedang tidak live" to true
            name.contains("UnknownHost") || msg.contains("not found", ignoreCase = true) ->
                "Username @$username tidak ditemukan atau tidak sedang live" to true
            msg.contains("rate limit", ignoreCase = true) || msg.contains("429") ->
                "Server penanda tangan TikTok membatasi permintaan, tunggu sebentar" to false
            msg.contains("Cloudflare", ignoreCase = true) || msg.contains("420") ->
                "Koneksi diblokir TikTok (Cloudflare), coba lagi nanti" to false
            else ->
                "Gagal terhubung: ${msg.ifBlank { name }}" to false
        }
    }

    private fun offerSpeech(text: String) {
        synchronized(queue) {
            queue.offer(text)
            ReaderState.setQueue(queue.size, queue.droppedCount)
        }
    }

    private fun startSpeechWorker() {
        speechJob?.cancel()
        speechJob = scope.launch(Dispatchers.Default) {
            while (isActive && !stopping) {
                val next = synchronized(queue) {
                    val item = queue.poll()
                    ReaderState.setQueue(queue.size, queue.droppedCount)
                    item
                }
                if (next == null) {
                    delay(150L)
                    continue
                }
                try {
                    val settings = SettingsStore.load(this@LiveReaderService)
                    withContext(Dispatchers.IO) {
                        ttsEngine().speak(next, settings.speechSpeed)
                    }
                    ReaderState.setTtsReady(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "gagal membacakan komentar", e)
                    ReaderState.setStatus(
                        ReaderStatus.ERROR,
                        "Suara gagal: ${e.message}",
                    )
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
                ttsEngine().ensureLoaded()
                ReaderState.setTtsReady(true)
                val settings = SettingsStore.load(this@LiveReaderService)
                ttsEngine().speak(
                    "Halo, ini suara Sentika. Komentar live akan dibacakan seperti ini.",
                    settings.speechSpeed,
                )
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
