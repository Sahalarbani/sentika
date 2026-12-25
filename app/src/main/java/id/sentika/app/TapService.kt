package id.sentika.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.random.Random

private const val TAG = "Sentika"

/**
 * Service aksesibilitas Sentika. Hanya melakukan gesture ketuk pada titik
 * yang dipilih user; tidak membaca isi layar (canRetrieveWindowContent
 * false di config). Overlay memakai TYPE_ACCESSIBILITY_OVERLAY sehingga
 * tidak butuh izin gambar di atas aplikasi lain.
 */
class TapService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tapJob: Job? = null

    private var windowManager: WindowManager? = null
    private var markerView: MarkerView? = null
    private var markerParams: WindowManager.LayoutParams? = null
    private var pillView: LinearLayout? = null
    private var pillLabel: TextView? = null
    private var pillParams: WindowManager.LayoutParams? = null

    // --- Overlay perekam di atas aplikasi lain ---
    private var captureView: CaptureView? = null
    private var captureParams: WindowManager.LayoutParams? = null
    private var recordPillView: LinearLayout? = null
    private var recordPillLabel: TextView? = null
    private var recordPillParams: WindowManager.LayoutParams? = null
    private var recorderArmed = false
    private var recordingActive = false
    private var forwarding = false
    private var forwardJob: Job? = null
    private var tickerJob: Job? = null
    private val recordedTaps = mutableListOf<RecordedTap>()
    private var firstRecordedDownAtMs = 0L
    private var forwardFailures = 0
    private data class ForwardItem(val x: Float, val y: Float, val durationMs: Long, val enqueuedAtMs: Long)
    private val forwardQueue = ArrayDeque<ForwardItem>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        EngineState.setServiceConnected(true)
        EngineState.setError(null)
        Log.i(TAG, "service terhubung")
        // Overlay TIDAK ditampilkan otomatis hanya karena aksesibilitas
        // aktif (bug v1.0.0: marker+pill muncul di atas aplikasi lain dan
        // tidak bisa dihapus user). Overlay hanya tampil atas permintaan
        // user dari aplikasi: Tampilkan overlay / Rekam di atas live /
        // Mulai. Lihat docs/STATE.md.
        EngineState.setOverlayVisible(false)
        scope.launch {
            combine(EngineState.running, EngineState.tapCount) { running, count ->
                running to count
            }.collect { (running, count) -> updatePill(running, count) }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Sentika tidak memproses event layar apa pun.
    }

    override fun onInterrupt() {
        Log.w(TAG, "service diinterupsi sistem")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        teardown("unbind")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown("destroy")
        scope.cancel()
        super.onDestroy()
    }

    private fun teardown(reason: String) {
        Log.i(TAG, "service berhenti: $reason")
        stopTapping()
        removeRecorderOverlay(save = false)
        removeOverlay()
        EngineState.setOverlayVisible(false)
        if (instance === this) instance = null
        EngineState.setServiceConnected(false)
    }

    // ---------- Overlay ----------

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /** Tampilkan marker + pill atas permintaan user dari aplikasi. */
    fun showOverlay() {
        if (captureView != null) {
            EngineState.setError("Selesaikan perekaman dulu.")
            return
        }
        if (markerView != null) {
            markerView?.visibility = View.VISIBLE
            pillView?.visibility = View.VISIBLE
            EngineState.setOverlayVisible(true)
            return
        }
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val metrics = resources.displayMetrics
        val markerSize = dp(72)

        val marker = MarkerView(this)
        val savedMarker = SettingsStore.loadMarkerPos(this)
        val mParams = WindowManager.LayoutParams(
            markerSize, markerSize,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedMarker?.first ?: (metrics.widthPixels - markerSize - dp(16))
            y = savedMarker?.second ?: (metrics.heightPixels * 2 / 3)
        }
        marker.setOnTouchListener(DragListener(mParams, wm) { x, y ->
            SettingsStore.saveMarkerPos(this, x, y)
        })

        val label = TextView(this).apply {
            text = "Mulai"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(6), dp(10))
        }
        // Tombol X terpisah di ujung pill: target sentuh 48dp, jauh dari
        // area Mulai/Stop, dan drag tidak memicunya (hanya ketukan tanpa
        // geser di zona X). Pencet X = overlay hilang total; bila sedang
        // berjalan ketukan dihentikan dulu (lihat hideOverlay).
        val close = TextView(this).apply {
            text = "\u00D7"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            contentDescription = "Sembunyikan overlay"
            layoutParams = LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.MATCH_PARENT)
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#E8436B"))
            }
            addView(label)
            addView(close)
        }
        val savedPill = SettingsStore.loadPillPos(this)
        val pParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedPill?.first ?: (metrics.widthPixels - dp(150))
            y = savedPill?.second ?: (metrics.heightPixels * 2 / 3 + markerSize + dp(12))
        }
        pill.setOnTouchListener(
            DragListener(
                pParams, wm,
                onTapAt = { tapX, viewWidth ->
                    if (tapX >= viewWidth - dp(48)) hideOverlay() else toggleTapping()
                },
            ) { x, y ->
                SettingsStore.savePillPos(this, x, y)
            }
        )

        try {
            wm.addView(marker, mParams)
            wm.addView(pill, pParams)
            markerView = marker
            markerParams = mParams
            pillView = pill
            pillLabel = label
            pillParams = pParams
            EngineState.setOverlayVisible(true)
            updatePill(EngineState.running.value, EngineState.tapCount.value)
            Log.i(TAG, "overlay tampil atas permintaan user")
        } catch (e: Exception) {
            Log.e(TAG, "overlay gagal tampil", e)
            EngineState.setError("Overlay gagal tampil: ${e.message}")
            runCatching { wm.removeView(marker) }
            runCatching { wm.removeView(pill) }
            EngineState.setOverlayVisible(false)
        }
    }

    /**
     * Sembunyikan semua overlay (marker, pill, lapisan tangkap perekam).
     * Bila ketukan sedang berjalan, ketukan dihentikan DULU supaya tidak
     * ada tap yang jalan tanpa kontrol terlihat. Bila perekaman overlay
     * sedang aktif/siaga, perekaman dibatalkan tanpa disimpan.
     * Menampilkan lagi: tombol Tampilkan overlay di aplikasi.
     */
    fun hideOverlay() {
        val wasRunning = EngineState.running.value
        if (wasRunning) stopTapping()
        removeRecorderOverlay(save = false)
        removeOverlay()
        EngineState.setOverlayVisible(false)
        Log.i(TAG, "overlay disembunyikan user wasRunning=$wasRunning")
    }

    private fun removeOverlay() {
        val wm = windowManager ?: return
        markerView?.let { runCatching { wm.removeView(it) } }
        pillView?.let { runCatching { wm.removeView(it) } }
        markerView = null
        pillView = null
        pillLabel = null
        markerParams = null
        pillParams = null
    }

    private fun updatePill(running: Boolean, count: Long) {
        pillLabel?.text = if (running) "Stop · ${count / 2} like · $count tap" else "Mulai"
        // Saat berjalan marker tidak boleh menelan ketukan hasil gesture;
        // saat berhenti marker bisa digeser untuk atur posisi.
        val params = markerParams ?: return
        val wm = windowManager ?: return
        val marker = markerView ?: return
        val wanted = if (running) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (params.flags != wanted) {
            params.flags = wanted
            runCatching { wm.updateViewLayout(marker, params) }
                .onFailure { Log.e(TAG, "update flag marker gagal", it) }
        }
    }

    /** Geser view overlay; ketukan tanpa geser diteruskan ke [onTap]. */
    private inner class DragListener(
        private val params: WindowManager.LayoutParams,
        private val wm: WindowManager,
        private val onTap: (() -> Unit)? = null,
        private val onTapAt: ((Float, Int) -> Unit)? = null,
        private val onMoved: (Int, Int) -> Unit,
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6)) {
                        moved = true
                    }
                    if (moved) {
                        params.x = startX + dx
                        params.y = startY + dy
                        runCatching { wm.updateViewLayout(view, params) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) {
                        onMoved(params.x, params.y)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        onTap?.invoke()
                        onTapAt?.invoke(event.x, view.width)
                    }
                    return true
                }
            }
            return false
        }
    }

    /** Lingkaran putus-putus penanda titik ketuk, sesuai mockup. */
    private inner class MarkerView(context: Context) : View(context) {
        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            color = Color.parseColor("#E8436B")
            pathEffect = DashPathEffect(floatArrayOf(dp(7).toFloat(), dp(5).toFloat()), 0f)
        }
        private val plusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            color = Color.parseColor("#E8436B")
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = minOf(width, height) / 2f - dp(4)
            canvas.drawCircle(cx, cy, radius, circlePaint)
            val arm = dp(8).toFloat()
            canvas.drawLine(cx - arm, cy, cx + arm, cy, plusPaint)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, plusPaint)
        }
    }


    // ---------- Overlay perekam di atas live ----------
    //
    // Keputusan user 2026-12-25: "gw rekam di atas live biar tau" — rekam
    // di atas aplikasi live langsung, bukan area dalam aplikasi, supaya
    // terasa konteks aslinya. Lapisan tangkap touchable akan menelan tap,
    // jadi tiap tap yang tertangkap dicatat lalu SEGERA diteruskan ke
    // aplikasi di bawahnya: lapisan sesaat dibuat FLAG_NOT_TOUCHABLE,
    // dispatchGesture di koordinat yang sama, lalu touchable lagi setelah
    // gesture selesai/dibatalkan. Selama not-touchable tap hasil
    // penerusan tidak bisa ikut terekam (cegah loop), tapi tap fisik user
    // pada jendela sesaat itu juga tidak terekam — risiko yang dicatat di
    // PRD dan wajib dites di HP (hati tetap muncul? jumlah tap terekam
    // sama dengan tap fisik?). Durasi gesture penerusan dibuat sependek
    // wajar (40-90 ms) dan latensinya diukur + dicatat log.

    /** Tampilkan overlay perekam (siaga). Pencet pill Rekam untuk mulai. */
    fun showRecorderOverlay() {
        if (captureView != null) return
        if (EngineState.running.value) {
            EngineState.setError("Stop ketukan dulu sebelum merekam.")
            return
        }
        val wm = windowManager ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
            .also { windowManager = it }
        val metrics = resources.displayMetrics

        val capture = CaptureView(this)
        val cParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }

        val label = TextView(this).apply {
            text = "Rekam"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(6), dp(10))
        }
        // X pada pill perekam: batalkan perekaman (tanpa simpan) dan
        // sembunyikan semua overlay, termasuk lapisan tangkap.
        val close = TextView(this).apply {
            text = "\u00D7"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            contentDescription = "Batalkan perekaman dan sembunyikan overlay"
            layoutParams = LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.MATCH_PARENT)
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#E8436B"))
            }
            addView(label)
            addView(close)
        }
        val pParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = metrics.widthPixels - dp(170)
            y = dp(72)
        }
        pill.setOnTouchListener(
            DragListener(
                pParams, wm,
                onTapAt = { tapX, viewWidth ->
                    if (tapX >= viewWidth - dp(48)) hideOverlay() else onRecordPillTap()
                },
            ) { _, _ -> }
        )
        try {
            // Pill ditambah SESUDAH lapisan tangkap: pill selalu di atas
            // dan selalu bisa dipencet (jalan keluar darurat).
            wm.addView(capture, cParams)
            wm.addView(pill, pParams)
            captureView = capture
            captureParams = cParams
            recordPillView = pill
            recordPillLabel = label
            recordPillParams = pParams
            EngineState.setOverlayVisible(true)
            recorderArmed = true
            recordingActive = false
            recordedTaps.clear()
            forwardFailures = 0
            markerView?.visibility = View.GONE
            pillView?.visibility = View.GONE
            Log.i(TAG, "overlay perekam siaga; buka live lalu pencet Rekam")
        } catch (e: Exception) {
            Log.e(TAG, "overlay perekam gagal tampil", e)
            EngineState.setError("Overlay perekam gagal tampil: ${e.message}")
            runCatching { wm.removeView(capture) }
            runCatching { wm.removeView(pill) }
            markerView?.visibility = View.VISIBLE
            pillView?.visibility = View.VISIBLE
            EngineState.setOverlayVisible(markerView != null)
        }
    }

    private fun onRecordPillTap() {
        if (!recordingActive) {
            recordingActive = true
            recordedTaps.clear()
            firstRecordedDownAtMs = 0L
            forwardFailures = 0
            setCaptureTouchable(true)
            updateRecordPill()
            tickerJob?.cancel()
            tickerJob = scope.launch {
                while (isActive && recordingActive) {
                    updateRecordPill()
                    delay(250L)
                }
            }
            Log.i(TAG, "rekam overlay mulai; tap di atas live sekarang")
        } else {
            removeRecorderOverlay(save = true)
        }
    }

    private fun updateRecordPill() {
        val pill = recordPillLabel ?: return
        pill.text = if (!recordingActive) {
            "Rekam"
        } else {
            val seconds = if (firstRecordedDownAtMs > 0L) {
                (SystemClock.elapsedRealtime() - firstRecordedDownAtMs) / 1000
            } else {
                0L
            }
            val fail = if (forwardFailures > 0) " · gagal terus $forwardFailures" else ""
            "Berhenti · ${recordedTaps.size} tap · ${seconds}d$fail"
        }
    }

    private fun setCaptureTouchable(touchable: Boolean) {
        val params = captureParams ?: return
        val view = captureView ?: return
        val wm = windowManager ?: return
        params.flags = if (touchable) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        runCatching { wm.updateViewLayout(view, params) }
            .onFailure { Log.e(TAG, "update flag lapisan tangkap gagal", it) }
    }

    /** Dipanggil CaptureView tiap tap selesai (down-up). */
    private fun onCapturedTap(x: Float, y: Float, downAtMs: Long, durationMs: Long) {
        if (!recordingActive || forwarding) return
        if (firstRecordedDownAtMs == 0L) firstRecordedDownAtMs = downAtMs
        recordedTaps.add(
            RecordedTap(
                tMs = downAtMs - firstRecordedDownAtMs,
                x = x,
                y = y,
                durationMs = durationMs.coerceIn(20L, 500L),
            )
        )
        updateRecordPill()
        // Teruskan ke aplikasi live di bawahnya secepatnya.
        forwardQueue.addLast(
            ForwardItem(
                x = x, y = y,
                durationMs = durationMs.coerceIn(40L, 90L),
                enqueuedAtMs = SystemClock.elapsedRealtime(),
            )
        )
        if (forwardJob?.isActive != true) {
            forwardJob = scope.launch { processForwardQueue() }
        }
    }

    private suspend fun processForwardQueue() {
        while (forwardQueue.isNotEmpty()) {
            val item = forwardQueue.removeFirst()
            forwarding = true
            setCaptureTouchable(false)
            val dispatchStart = SystemClock.elapsedRealtime()
            val ok = dispatchTap(item.x, item.y, item.durationMs)
            val doneAt = SystemClock.elapsedRealtime()
            forwarding = false
            if (recordingActive) setCaptureTouchable(true)
            Log.i(
                TAG,
                "terus tap (${item.x},${item.y}) ok=$ok " +
                    "antri=${dispatchStart - item.enqueuedAtMs}ms " +
                    "gesture=${doneAt - dispatchStart}ms sisaAntrian=${forwardQueue.size}",
            )
            if (!ok) {
                forwardFailures++
                EngineState.setError(
                    "Penerusan tap ke live gagal $forwardFailures kali; " +
                        "like mungkin tidak masuk. Lihat logcat tag Sentika."
                )
                updateRecordPill()
            }
        }
    }

    /**
     * Bersihkan overlay perekam total. Bila [save], rekaman divalidasi
     * dan disimpan; rekaman terlalu pendek ditolak dengan pesan terlihat.
     */
    fun removeRecorderOverlay(save: Boolean) {
        if (captureView == null && recordPillView == null) return
        val wasRecording = recordingActive
        recordingActive = false
        recorderArmed = false
        tickerJob?.cancel()
        tickerJob = null
        forwardJob?.cancel()
        forwardJob = null
        forwardQueue.clear()
        forwarding = false
        val wm = windowManager
        captureView?.let { runCatching { wm?.removeView(it) } }
        recordPillView?.let { runCatching { wm?.removeView(it) } }
        captureView = null
        captureParams = null
        recordPillView = null
        recordPillLabel = null
        recordPillParams = null
        if (save && wasRecording) {
            // Rekaman selesai: tampilkan marker+pill supaya user bisa
            // langsung Mulai putar ulang. Bila overlay normal belum ada
            // (rekam dimulai dari aplikasi), buat sekarang.
            if (markerView == null) {
                showOverlay()
            } else {
                markerView?.visibility = View.VISIBLE
                pillView?.visibility = View.VISIBLE
                EngineState.setOverlayVisible(true)
            }
        }
        // save=false (X / sembunyi / service mati): overlay normal TIDAK
        // dimunculkan lagi; pemanggil yang menentukan (hideOverlay
        // menghapusnya, teardown menghapusnya).
        Log.i(TAG, "overlay perekam dibersihkan save=$save wasRecording=$wasRecording")
        if (save && wasRecording) {
            val problem = RecordingLogic.validate(recordedTaps)
            if (problem != null) {
                Log.w(TAG, "rekaman overlay ditolak: $problem")
                EngineState.setError(problem)
            } else {
                RecordingStore.save(
                    this,
                    Recording(
                        createdAtMs = System.currentTimeMillis(),
                        taps = recordedTaps.toList(),
                    ),
                )
                EngineState.setError(
                    if (forwardFailures > 0) {
                        "Rekaman tersimpan, tapi $forwardFailures tap gagal diteruskan ke live."
                    } else {
                        null
                    }
                )
                EngineState.bumpRecordingVersion()
            }
        }
        recordedTaps.clear()
    }

    /**
     * Lapisan tangkap transparan layar penuh: bingkai tipis saja.
     * Koordinat yang dicatat adalah koordinat layar asli (rawX/rawY);
     * putar ulang tetap dipetakan relatif centroid ke titik target
     * overlay, jadi pola geser jari terbawa ke mana pun titik digeser.
     */
    private inner class CaptureView(context: Context) : View(context) {
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            color = Color.parseColor("#E8436B")
        }
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var downAtMs = 0L
        private var downX = 0f
        private var downY = 0f

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val inset = dp(2).toFloat()
            canvas.drawRect(inset, inset, width - inset, height - inset, borderPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    downAtMs = SystemClock.elapsedRealtime()
                    downX = event.rawX
                    downY = event.rawY
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (event.getPointerId(0) == activePointerId) {
                        val duration = SystemClock.elapsedRealtime() - downAtMs
                        onCapturedTap(downX, downY, downAtMs, duration)
                    }
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    return true
                }
            }
            return true
        }
    }

    // ---------- Mesin ketuk ----------

    fun toggleTapping() {
        if (EngineState.running.value) stopTapping() else startTapping()
    }

    fun startTapping() {
        if (tapJob?.isActive == true) return
        if (captureView != null) {
            EngineState.setError("Selesaikan perekaman dulu sebelum Mulai.")
            return
        }
        // Mulai dari aplikasi pun overlay harus tampil: kontrol Stop
        // wajib terlihat selama ketukan berjalan.
        showOverlay()
        if (markerView == null) {
            EngineState.setError("Overlay gagal tampil, ketukan tidak dimulai.")
            return
        }
        val settings = SettingsStore.load(this)
        val engine = RhythmEngine(
            seed = Random.nextLong(),
            mode = settings.mode,
            speed = settings.speed,
            minMs = settings.minMs,
            maxMs = settings.maxMs,
            jitterPx = settings.jitterPx,
        )
        val deadline = if (settings.timerMinutes > 0) {
            SystemClock.elapsedRealtime() + settings.timerMinutes * 60_000L
        } else {
            Long.MAX_VALUE
        }
        EngineState.resetCount()
        EngineState.setError(null)
        EngineState.setRunning(true)
        val recording = if (settings.useRecording) RecordingStore.load(this) else null
        Log.i(
            TAG,
            "mulai mode=${settings.mode} speed=${settings.speed} " +
                "min=${settings.minMs} max=${settings.maxMs} jitter=${settings.jitterPx} " +
                "timer=${settings.timerMinutes}m rekaman=${recording?.taps?.size ?: 0} tap " +
                "playbackSpeed=${settings.playbackSpeed}",
        )
        tapJob = scope.launch {
            try {
                if (recording != null) {
                    playRecording(recording, settings, deadline)
                } else {
                    playRhythm(engine, deadline)
                }
            } finally {
                EngineState.setRunning(false)
                Log.i(TAG, "berhenti. total tap=${EngineState.tapCount.value} perkiraan like=${EngineState.tapCount.value / 2}")
            }
        }
    }

    /** Fallback: aliran tap kontinu dari mesin ritme. */
    private suspend fun playRhythm(engine: RhythmEngine, deadline: Long) {
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val step = engine.next()
            delay(step.delayBeforeMs)
            if (!tapOnce(step.offsetX, step.offsetY, step.touchDurationMs, deadline)) break
        }
    }

    /** Jalur utama: putar ulang rekaman gerakan user berulang (loop). */
    private suspend fun playRecording(
        recording: Recording, settings: SentikaSettings, deadline: Long,
    ) {
        val baseSeed = Random.nextLong()
        var loopIndex = 0L
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val steps = RecordingLogic.playbackSteps(
                recording, settings.playbackSpeed, baseSeed + loopIndex,
            )
            loopIndex++
            for (step in steps) {
                delay(step.delayBeforeMs)
                if (!tapOnce(step.offsetX, step.offsetY, step.durationMs, deadline)) return
            }
        }
    }

    /** Satu tap di titik target overlay + offset. False = berhenti. */
    private suspend fun tapOnce(
        offsetX: Float, offsetY: Float, durationMs: Long, deadline: Long,
    ): Boolean {
        if (!kotlinx.coroutines.currentCoroutineContext().isActive) return false
        if (SystemClock.elapsedRealtime() >= deadline) {
            Log.i(TAG, "timer habis, berhenti. total=${EngineState.tapCount.value}")
            return false
        }
        val params = markerParams
        val marker = markerView
        if (params == null || marker == null) {
            Log.e(TAG, "overlay hilang saat berjalan, berhenti")
            EngineState.setError("Overlay hilang, ketukan dihentikan.")
            return false
        }
        val x = params.x + marker.width / 2f + offsetX
        val y = params.y + marker.height / 2f + offsetY
        val ok = dispatchTap(x, y, durationMs)
        if (ok) {
            EngineState.incrementCount()
        } else {
            Log.w(TAG, "gesture ditolak/dibatalkan di ($x,$y)")
            delay(400L)
        }
        return true
    }

    fun stopTapping() {
        tapJob?.cancel()
        tapJob = null
        EngineState.setRunning(false)
    }

    private suspend fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        Log.w(TAG, "gesture dibatalkan sistem")
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!dispatched) {
                Log.e(TAG, "dispatchGesture mengembalikan false")
                EngineState.setError("Ketukan ditolak sistem, lihat logcat tag Sentika.")
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    companion object {
        @Volatile
        var instance: TapService? = null
            private set
    }
}
