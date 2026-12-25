package id.sentika.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Bg = Color(0xFF121212)
private val Surface = Color(0xFF1E1E1E)
private val SurfaceMuted = Color(0xFF242424)
private val Accent = Color(0xFFE8436B)
private val TextMain = Color(0xFFF2F2F2)
private val TextMuted = Color(0xFFB3B3B3)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    background = Bg,
                    surface = Surface,
                    onBackground = TextMain,
                    onSurface = TextMain,
                )
            ) {
                SentikaScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SentikaScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(SettingsStore.load(context)) }
    val connected by EngineState.serviceConnected.collectAsStateWithLifecycle()
    val overlayVisible by EngineState.overlayVisible.collectAsStateWithLifecycle()
    val running by EngineState.running.collectAsStateWithLifecycle()
    val tapCount by EngineState.tapCount.collectAsStateWithLifecycle()
    val lastError by EngineState.lastError.collectAsStateWithLifecycle()
    val recordingVersion by EngineState.recordingVersion.collectAsStateWithLifecycle()

    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateProgress by remember { mutableStateOf<Int?>(null) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var recording by remember { mutableStateOf(RecordingStore.load(context)) }
    var showRecordScreen by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(0) }

    if (showRecordScreen) {
        RecordScreen(
            onCancel = { showRecordScreen = false },
            onSaved = { saved ->
                recording = saved
                settings = settings.copy(useRecording = true)
                SettingsStore.save(context, settings)
                showRecordScreen = false
            },
        )
        return
    }

    fun update(newSettings: SentikaSettings) {
        settings = newSettings
        SettingsStore.save(context, newSettings)
    }

    // Rekaman overlay tersimpan saat user kembali ke aplikasi: muat ulang.
    LaunchedEffect(recordingVersion) {
        recording = RecordingStore.load(context)
    }

    // Cek update senyap saat aplikasi dibuka; panel hanya bila ada versi baru.
    LaunchedEffect(Unit) {
        try {
            val info = withContext(Dispatchers.IO) {
                Updater.checkLatest(BuildConfig.VERSION_NAME)
            }
            updateInfo = info
            if (info != null) Log.i("Sentika", "update tersedia: ${info.version}")
        } catch (e: Exception) {
            Log.e("Sentika", "cek update gagal", e)
            updateError = "Cek update gagal: ${e.message}"
        }
    }

    Scaffold(
        containerColor = Bg,
        bottomBar = {
            NavigationBar(containerColor = Surface) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Filled.Favorite, contentDescription = null) },
                    label = { Text("Ketuk Live") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                    label = { Text("Baca Komentar") },
                )
            }
        },
    ) { innerPadding ->
        if (selectedTab == 1) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(Bg)
            ) {
                ReaderScreen(
                    settings = settings,
                    onSettingsChange = { update(it) },
                )
            }
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Favorite,
                    contentDescription = null,
                    tint = Accent,
                    modifier = Modifier.size(30.dp),
                )
                Spacer(Modifier.size(10.dp))
                Column {
                    Text("Sentika", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextMain)
                    Text("Teman nonton live", fontSize = 13.sp, color = TextMuted)
                }
            }

            updateInfo?.let { info ->
                SettingCard {
                    Text(
                        "Versi baru ${info.version} tersedia",
                        fontWeight = FontWeight.SemiBold, color = TextMain,
                    )
                    updateProgress?.let { progress ->
                        Text("Mengunduh $progress%", color = TextMuted, fontSize = 13.sp)
                    }
                    Button(
                        onClick = {
                            val apk = downloadedApk
                            if (apk != null) {
                                try {
                                    Updater.install(context, apk)
                                } catch (e: Exception) {
                                    updateError = e.message
                                }
                            } else {
                                updateProgress = 0
                                updateError = null
                                scope.launch {
                                    try {
                                        val file = withContext(Dispatchers.IO) {
                                            Updater.downloadAndVerify(context, info) { p ->
                                                scope.launch { updateProgress = p }
                                            }
                                        }
                                        downloadedApk = file
                                        updateProgress = null
                                        Updater.install(context, file)
                                    } catch (e: Exception) {
                                        Log.e("Sentika", "update gagal", e)
                                        updateProgress = null
                                        updateError = e.message
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Accent),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (downloadedApk != null) "Pasang update" else "Unduh dan pasang")
                    }
                }
            }

            SettingCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Aksesibilitas", fontWeight = FontWeight.SemiBold, color = TextMain)
                        Text(
                            if (connected) "Aktif" else "Belum aktif",
                            color = if (connected) Accent else TextMuted,
                            fontSize = 13.sp,
                        )
                    }
                    if (!connected) {
                        OutlinedButton(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }) {
                            Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Buka pengaturan")
                        }
                    }
                }
                if (!connected) {
                    Text(
                        "Aktifkan Sentika di Pengaturan > Aksesibilitas. " +
                            "Sentika tidak membaca isi layar.",
                        color = TextMuted, fontSize = 13.sp,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Overlay melayang", color = TextMain, fontSize = 14.sp)
                        Text(
                            when {
                                !connected -> "Aktifkan aksesibilitas dulu"
                                overlayVisible -> "Sedang tampil di atas aplikasi lain"
                                else -> "Sedang disembunyikan"
                            },
                            color = TextMuted, fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = overlayVisible,
                        onCheckedChange = { show ->
                            val service = TapService.instance
                            if (service == null) {
                                context.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } else if (show) {
                                service.showOverlay()
                            } else {
                                service.hideOverlay()
                            }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = Accent),
                    )
                }
                Text(
                    "Overlay tidak muncul sendiri. Tombol \u00D7 di ujung tombol " +
                        "melayang menyembunyikannya lagi; bila sedang berjalan, " +
                        "ketukan dihentikan dulu.",
                    color = TextMuted, fontSize = 12.sp,
                )
            }

            SettingCard {
                Text("Rekaman Gerakan", fontWeight = FontWeight.SemiBold, color = TextMain)
                val saved = recording
                if (saved == null) {
                    Text(
                        "Belum ada rekaman. Rekam pola tap kamu sendiri di atas " +
                            "live, lalu Sentika memutarnya berulang di titik target. " +
                            "Tanpa rekaman, mode ritme di bawah yang dipakai.",
                        color = TextMuted, fontSize = 13.sp,
                    )
                } else {
                    val date = SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
                        .format(Date(saved.createdAtMs))
                    Text(
                        "$date · ${saved.durationMs / 1000} detik · ${saved.taps.size} tap · " +
                            "${"%.1f".format(saved.tapsPerSecond)} tap/detik",
                        color = TextMuted, fontSize = 13.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Pakai rekaman saya", color = TextMain, fontSize = 14.sp)
                        Switch(
                            checked = settings.useRecording,
                            onCheckedChange = { update(settings.copy(useRecording = it)) },
                            colors = SwitchDefaults.colors(checkedTrackColor = Accent),
                        )
                    }
                    Text(
                        "Kecepatan putar: ${"%.2f".format(settings.playbackSpeed)}x",
                        color = TextMain, fontSize = 14.sp,
                    )
                    Slider(
                        value = settings.playbackSpeed,
                        onValueChange = { update(settings.copy(playbackSpeed = it)) },
                        valueRange = 0.8f..1.2f,
                        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
                    )
                }
                Text(
                    "Rekam di atas live: buka live-nya, pencet Rekam pada tombol " +
                        "melayang, tap seperti biasa (tap diteruskan ke live), " +
                        "lalu pencet Berhenti. Anjuran 15-30 detik.",
                    color = TextMuted, fontSize = 12.sp,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val service = TapService.instance
                            if (service == null) {
                                context.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } else {
                                service.showRecorderOverlay()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    ) {
                        Text(if (saved == null) "Rekam di atas live" else "Rekam ulang di live")
                    }
                    OutlinedButton(onClick = { showRecordScreen = true }) {
                        Text("Rekam di dalam app")
                    }
                    if (saved != null) {
                        OutlinedButton(onClick = {
                            RecordingStore.delete(context)
                            recording = null
                        }) {
                            Text("Hapus")
                        }
                    }
                }
                Text(
                    "Rekam di dalam app adalah cadangan bila perekaman di atas " +
                        "live bermasalah di HP kamu.",
                    color = TextMuted, fontSize = 12.sp,
                )
            }

            SettingCard {
                Text("Mode ritme", fontWeight = FontWeight.SemiBold, color = TextMain)
                ModeOption(
                    title = "Manusia Cepat",
                    description = "Tap terus tanpa jeda istirahat, jeda antar tap " +
                        "130-230 ms naik-turun pelan seperti ritme jari. Terbaca " +
                        "sebagai double-tap beruntun.",
                    selected = settings.mode == RhythmMode.MANUSIA_CEPAT,
                    onClick = { update(settings.copy(mode = RhythmMode.MANUSIA_CEPAT)) },
                )
                ModeOption(
                    title = "Acak Biasa",
                    description = "Tap terus dengan jeda antar tap acak rata dalam " +
                        "rentang yang kamu tentukan.",
                    selected = settings.mode == RhythmMode.ACAK_BIASA,
                    onClick = { update(settings.copy(mode = RhythmMode.ACAK_BIASA)) },
                )

                if (settings.mode == RhythmMode.MANUSIA_CEPAT) {
                    Text(
                        "Kecepatan: ${"%.2f".format(settings.speed)}x",
                        color = TextMain, fontSize = 14.sp,
                    )
                    Slider(
                        value = settings.speed,
                        onValueChange = { update(settings.copy(speed = it)) },
                        valueRange = 0.8f..1.4f,
                        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
                    )
                    Text(
                        "Tanpa jeda istirahat. Jeda antar tap dijaga di bawah 300 ms " +
                            "supaya tetap terbaca double-tap.",
                        color = TextMuted, fontSize = 12.sp,
                    )
                } else {
                    Text(
                        "Jeda antar tap: ${settings.minMs}-${settings.maxMs} ms",
                        color = TextMain, fontSize = 14.sp,
                    )
                    Text("Minimum ${settings.minMs} ms", color = TextMuted, fontSize = 12.sp)
                    Slider(
                        value = settings.minMs.toFloat(),
                        onValueChange = {
                            val min = it.toInt()
                            update(
                                settings.copy(
                                    minMs = min,
                                    maxMs = maxOf(settings.maxMs, min),
                                )
                            )
                        },
                        valueRange = 80f..400f,
                        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
                    )
                    Text("Maksimum ${settings.maxMs} ms", color = TextMuted, fontSize = 12.sp)
                    Slider(
                        value = settings.maxMs.toFloat(),
                        onValueChange = {
                            update(settings.copy(maxMs = maxOf(it.toInt(), settings.minMs)))
                        },
                        valueRange = 90f..600f,
                        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
                    )
                    if (settings.maxMs > 300) {
                        Text(
                            "Peringatan: jeda antar tap di atas 300 ms tidak terbaca " +
                                "sebagai double-tap, like bisa tidak masuk.",
                            color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            SettingCard {
                Text(
                    "Geser posisi acak: ±${settings.jitterPx} px",
                    fontWeight = FontWeight.SemiBold, color = TextMain,
                )
                Slider(
                    value = settings.jitterPx.toFloat(),
                    onValueChange = { update(settings.copy(jitterPx = it.toInt())) },
                    valueRange = 0f..40f,
                    colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
                )
            }

            SettingCard {
                Text("Berhenti otomatis", fontWeight = FontWeight.SemiBold, color = TextMain)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 15, 30, 60, 120).forEach { minutes ->
                        FilterChip(
                            selected = settings.timerMinutes == minutes,
                            onClick = { update(settings.copy(timerMinutes = minutes)) },
                            label = { Text(if (minutes == 0) "Mati" else "$minutes mnt") },
                        )
                    }
                }
            }

            SettingCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Perkiraan like sesi ini", color = TextMuted, fontSize = 13.sp)
                        Text(
                            "${tapCount / 2}",
                            fontSize = 28.sp, fontWeight = FontWeight.Bold, color = TextMain,
                        )
                        Text("$tapCount tap", color = TextMuted, fontSize = 12.sp)
                    }
                    Text(
                        if (running) "Berjalan" else "Berhenti",
                        color = if (running) Accent else TextMuted,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                lastError?.let {
                    Text(it, color = Accent, fontSize = 13.sp)
                }
            }

            Button(
                onClick = {
                    val service = TapService.instance
                    if (service == null) {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } else {
                        service.toggleTapping()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Icon(
                    if (running) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = null,
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    when {
                        running -> "Stop"
                        connected -> "Mulai"
                        else -> "Aktifkan aksesibilitas dulu"
                    },
                    fontSize = 17.sp, fontWeight = FontWeight.Bold,
                )
            }

            Text(
                "Cara pakai: tampilkan overlay di kartu Aksesibilitas di atas, " +
                    "geser lingkaran putus-putus ke titik tujuan di layar live, " +
                    "lalu tekan Mulai pada tombol melayang. Tombol melayang juga bisa " +
                    "digeser dan dipakai untuk Stop tanpa keluar dari live. " +
                    "Tombol \u00D7 di ujungnya menyembunyikan overlay.",
                color = TextMuted, fontSize = 13.sp,
            )
            SettingCard {
                Text(
                    "Pembaruan aplikasi",
                    fontWeight = FontWeight.SemiBold, color = TextMain,
                )
                Text(
                    "Versi terpasang: v${BuildConfig.VERSION_NAME}",
                    color = TextMuted, fontSize = 13.sp,
                )
                updateStatus?.let {
                    Text(it, color = TextMuted, fontSize = 13.sp)
                }
                updateError?.let {
                    Text(it, color = TextMuted, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        checkingUpdate = true
                        updateError = null
                        updateStatus = "Memeriksa pembaruan..."
                        scope.launch {
                            try {
                                val info = withContext(Dispatchers.IO) {
                                    Updater.checkLatest(BuildConfig.VERSION_NAME)
                                }
                                updateInfo = info
                                updateStatus = if (info == null) {
                                    "Sudah versi terbaru."
                                } else {
                                    "Versi baru ${info.version} tersedia di kartu atas."
                                }
                            } catch (e: Exception) {
                                Log.e("Sentika", "cek update manual gagal", e)
                                updateStatus = null
                                updateError = "Cek update gagal: ${e.message}"
                            } finally {
                                checkingUpdate = false
                            }
                        }
                    },
                    enabled = !checkingUpdate,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (checkingUpdate) "Memeriksa..." else "Cek update")
                }
            }
        }
    }
}

@Composable
private fun SettingCard(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun ModeOption(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) SurfaceMuted else Bg,
                RoundedCornerShape(14.dp),
            )
            .clickable { onClick() }
            .padding(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                color = if (selected) Accent else TextMain,
                fontWeight = FontWeight.SemiBold,
            )
            Text(description, color = TextMuted, fontSize = 13.sp)
        }
    }
}

/**
 * Layar Rekam Gerakan. Rekaman dilakukan di dalam aplikasi, bukan overlay
 * transparan di atas live, karena overlay perekam akan menelan sentuhan
 * dan live tidak menerima tap selama merekam.
 */
@Composable
private fun RecordScreen(onCancel: () -> Unit, onSaved: (Recording) -> Unit) {
    val context = LocalContext.current
    val taps = remember { mutableStateListOf<RecordedTap>() }
    var firstTapAtMs by remember { mutableLongStateOf(0L) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var error by remember { mutableStateOf<String?>(null) }
    var lastTap by remember { mutableStateOf<Pair<Float, Float>?>(null) }

    LaunchedEffect(firstTapAtMs) {
        while (firstTapAtMs > 0L) {
            elapsedMs = android.os.SystemClock.elapsedRealtime() - firstTapAtMs
            kotlinx.coroutines.delay(100L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Rekam Gerakan", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextMain)
                Text(
                    "${elapsedMs / 1000} detik · ${taps.size} tap · " +
                        if (elapsedMs > 0) {
                            "${"%.1f".format(taps.size * 1000.0 / elapsedMs)} tap/detik · " +
                                "perkiraan ${taps.size / 2} like"
                        } else {
                            "belum mulai"
                        },
                    color = TextMuted, fontSize = 13.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCancel) { Text("Batal") }
                Button(
                    onClick = {
                        val problem = RecordingLogic.validate(taps)
                        if (problem != null) {
                            error = problem
                        } else {
                            val recording = Recording(
                                createdAtMs = System.currentTimeMillis(),
                                taps = taps.toList(),
                            )
                            RecordingStore.save(context, recording)
                            onSaved(recording)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                ) { Text("Selesai") }
            }
        }
        Text(
            "Tap di area ini seperti saat nonton live. Rekaman mulai pada tap " +
                "pertama. Anjuran rekam 15-30 detik supaya loopnya panjang dan " +
                "tidak gampang dikenali pola ulangnya.",
            color = TextMuted, fontSize = 13.sp,
        )
        error?.let {
            Text(it, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Surface, RoundedCornerShape(20.dp))
                .border(2.dp, Accent, RoundedCornerShape(20.dp))
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = { offset ->
                            val downAt = android.os.SystemClock.elapsedRealtime()
                            if (firstTapAtMs == 0L) firstTapAtMs = downAt
                            tryAwaitRelease()
                            val upAt = android.os.SystemClock.elapsedRealtime()
                            taps.add(
                                RecordedTap(
                                    tMs = downAt - firstTapAtMs,
                                    x = offset.x,
                                    y = offset.y,
                                    durationMs = (upAt - downAt).coerceIn(20L, 500L),
                                )
                            )
                            lastTap = offset.x to offset.y
                            error = null
                        }
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            if (taps.isEmpty()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Filled.Favorite,
                        contentDescription = null,
                        tint = Accent,
                        modifier = Modifier.size(44.dp),
                    )
                    Text("Tap di sini terus seperti nonton live", color = TextMuted)
                }
            }
            lastTap?.let { (x, y) ->
                Box(
                    modifier = Modifier
                        .offset { IntOffset(x.toInt() - 28, y.toInt() - 28) }
                        .size(56.dp)
                        .border(2.dp, Accent, RoundedCornerShape(999.dp))
                        .align(Alignment.TopStart),
                )
            }
        }
    }
}
