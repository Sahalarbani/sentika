package id.sentika.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val ReaderBg = Color(0xFF121212)
private val ReaderSurface = Color(0xFF1E1E1E)
private val ReaderAccent = Color(0xFFE8436B)
private val ReaderText = Color(0xFFF2F2F2)
private val ReaderMuted = Color(0xFFB3B3B3)

/**
 * Layar Baca Komentar Live: hubungkan ke username TikTok host, komentar
 * dibacakan suara offline build-in Sentika. Tidak butuh login TikTok.
 */
@Composable
fun ReaderScreen(
    settings: SentikaSettings,
    onSettingsChange: (SentikaSettings) -> Unit,
) {
    val context = LocalContext.current
    val status by ReaderState.status.collectAsStateWithLifecycle()
    val statusText by ReaderState.statusText.collectAsStateWithLifecycle()
    val comments by ReaderState.comments.collectAsStateWithLifecycle()
    val queueSize by ReaderState.queueSize.collectAsStateWithLifecycle()
    val dropped by ReaderState.dropped.collectAsStateWithLifecycle()
    val ttsReady by ReaderState.ttsReady.collectAsStateWithLifecycle()
    val voiceStatus by ReaderState.voiceStatus.collectAsStateWithLifecycle()
    var username by remember { mutableStateOf(settings.tiktokUsername) }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Ditolak pun service tetap jalan, notifikasi saja tidak tampil. */ }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val active = status == ReaderStatus.MENGHUBUNGKAN || status == ReaderStatus.TERHUBUNG

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column {
            Text(
                "Baca Komentar Live",
                fontSize = 24.sp, fontWeight = FontWeight.Bold, color = ReaderText,
            )
            Text(
                "Komentar live dibacakan suara Gadis online kecepatan " +
                    "normal, tanpa TTS HP dan tanpa login TikTok. Bila " +
                    "online gagal, otomatis memakai suara offline cadangan.",
                color = ReaderMuted, fontSize = 13.sp,
            )
        }

        ReaderCard {
            Text("Username host live", fontWeight = FontWeight.SemiBold, color = ReaderText)
            OutlinedTextField(
                value = username,
                onValueChange = { username = it.trim() },
                placeholder = { Text("misal: namaakunlive atau tempel URL profil") },
                singleLine = true,
                enabled = !active,
                modifier = Modifier.fillMaxWidth(),
            )
            val cleanUsername = TikTokUsername.normalize(username)
            val defaultUsername = TikTokUsername.normalize(settings.tiktokUsername)
            Text(
                when {
                    defaultUsername.isEmpty() ->
                        "Belum ada username default. Isi username lalu tekan Jadikan default; " +
                            "setiap aplikasi dibuka field ini terisi default itu."
                    cleanUsername == defaultUsername ->
                        "Username default kamu: @$defaultUsername"
                    else ->
                        "Username default kamu: @$defaultUsername. " +
                            "Username di atas hanya untuk sesi ini dan tidak mengganti default."
                },
                color = ReaderMuted, fontSize = 12.sp,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onSettingsChange(settings.copy(tiktokUsername = cleanUsername))
                    },
                    enabled = !active && cleanUsername.isNotEmpty() &&
                        cleanUsername != defaultUsername,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Jadikan default")
                }
                OutlinedButton(
                    onClick = { username = defaultUsername },
                    enabled = !active && defaultUsername.isNotEmpty() &&
                        cleanUsername != defaultUsername,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Pakai default")
                }
            }
            Text(
                "Status: $statusText",
                color = if (status == ReaderStatus.TERHUBUNG) ReaderAccent else ReaderMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (active) {
                Text(
                    "Antrean baca: $queueSize (utamakan terbaru)" +
                        if (dropped > 0) " · $dropped terbuang karena basi/menumpuk" else "",
                    color = ReaderMuted, fontSize = 13.sp,
                )
            }
            Button(
                onClick = {
                    if (active) {
                        LiveReaderService.disconnect(context)
                    } else {
                        ensureNotificationPermission()
                        val clean = TikTokUsername.normalize(username)
                        // Sengaja tidak menyimpan ke default: mengganti
                        // username untuk sesi ini tidak menghapus default.
                        LiveReaderService.connect(context, clean)
                    }
                },
                enabled = active || TikTokUsername.normalize(username).isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = ReaderAccent),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text(
                    if (active) "Putuskan" else "Hubungkan",
                    fontSize = 17.sp, fontWeight = FontWeight.Bold,
                )
            }
            OutlinedButton(
                onClick = {
                    ensureNotificationPermission()
                    LiveReaderService.testVoice(context)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Tes Suara (${settings.voice.label})")
            }
            Text(
                "Tes memakai suara terpilih di bawah. Gadis/Ardi online " +
                    "butuh internet; bila gagal, tes otomatis memakai " +
                    "suara offline cadangan dan alasannya tampil di sini.",
                color = ReaderMuted, fontSize = 12.sp,
            )
        }

        if (voiceStatus.isNotBlank()) {
            Text(voiceStatus, color = ReaderMuted, fontSize = 12.sp)
        }

        ReaderCard {
            Text("Suara pembaca", fontWeight = FontWeight.SemiBold, color = ReaderText)
            Text(
                "Utama: Gadis online kecepatan normal (butuh internet, " +
                    "jalur tidak resmi Microsoft bisa berubah/dibatasi; " +
                    "gagal = otomatis cadangan offline). Tutur Indonesia " +
                    "offline (CC BY 4.0) terbundel di APK. Supertonic " +
                    "laki-laki unduhan opsional sekitar 145 MB.",
                color = ReaderMuted, fontSize = 12.sp,
            )
            VoiceChoice.entries.forEach { voice ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        voice.label,
                        color = if (settings.voice == voice) ReaderAccent else ReaderText,
                        fontSize = 14.sp,
                        fontWeight = if (settings.voice == voice) {
                            FontWeight.Bold
                        } else {
                            FontWeight.Normal
                        },
                    )
                    OutlinedButton(
                        onClick = { onSettingsChange(settings.copy(voice = voice)) },
                        enabled = settings.voice != voice,
                    ) {
                        Text(if (settings.voice == voice) "Dipakai" else "Pakai")
                    }
                }
            }
            SupertonicDownloadRow(
                onUseSupertonic = {
                    onSettingsChange(
                        settings.copy(voice = VoiceChoice.SUPERTONIC_LAKI_LAKI)
                    )
                },
            )
        }

        ReaderCard {
            Text("API key EulerStream (opsional)", fontWeight = FontWeight.SemiBold, color = ReaderText)
            Text(
                "Koneksi live ditandatangani server EulerStream. Bila status " +
                    "menyebut akses anonim ditolak, daftar gratis di " +
                    "eulerstream.com lalu tempel API key kamu di sini. " +
                    "Key hanya disimpan di HP ini.",
                color = ReaderMuted, fontSize = 12.sp,
            )
            OutlinedTextField(
                value = settings.eulerApiKey,
                onValueChange = { onSettingsChange(settings.copy(eulerApiKey = it.trim())) },
                placeholder = { Text("Kosongkan bila tidak punya") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ReaderCard {
            Text("Pengaturan baca", fontWeight = FontWeight.SemiBold, color = ReaderText)
            ReaderToggle(
                title = "Baca nama pengirim",
                checked = settings.readSenderName,
                onChange = { onSettingsChange(settings.copy(readSenderName = it)) },
            )
            ReaderToggle(
                title = "Umumkan hadiah",
                checked = settings.announceGift,
                onChange = { onSettingsChange(settings.copy(announceGift = it)) },
            )
            ReaderToggle(
                title = "Umumkan pengikut baru",
                checked = settings.announceFollow,
                onChange = { onSettingsChange(settings.copy(announceFollow = it)) },
            )
            Text(
                "Kecepatan suara offline: ${"%.2f".format(settings.speechSpeed)}x (online selalu normal)",
                color = ReaderText, fontSize = 14.sp,
            )
            Slider(
                value = settings.speechSpeed,
                onValueChange = { onSettingsChange(settings.copy(speechSpeed = it)) },
                valueRange = 0.7f..1.5f,
                colors = SliderDefaults.colors(
                    thumbColor = ReaderAccent,
                    activeTrackColor = ReaderAccent,
                ),
            )
            Text(
                "Komentar emoji saja, tautan, dan spam berulang disaring. " +
                    "Antrean pendek utamakan komentar terbaru: yang umurnya " +
                    "lewat 10 detik dibuang, jadi bacaan tidak ketinggalan momen.",
                color = ReaderMuted, fontSize = 12.sp,
            )
        }

        ReaderCard {
            Text("Komentar terakhir", fontWeight = FontWeight.SemiBold, color = ReaderText)
            if (comments.isEmpty()) {
                Text(
                    "Belum ada komentar masuk.",
                    color = ReaderMuted, fontSize = 13.sp,
                )
            } else {
                comments.forEach { comment ->
                    Column {
                        Text(
                            comment.sender.ifBlank { "Penonton" },
                            color = ReaderAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(comment.text, color = ReaderText, fontSize = 14.sp)
                    }
                }
            }
        }

        Text(
            "Pembaca komentar memakai library tidak resmi hasil reverse " +
                "engineering (TikTokLiveJava). TikTok bisa mengubah protokolnya " +
                "kapan saja sehingga koneksi bisa berhenti bekerja; error akan " +
                "ditampilkan di status di atas. Saat berjalan, notifikasi " +
                "Sentika tampil dan ada tombol Berhenti di sana. Musik latar " +
                "akan mengecil saat komentar dibacakan.",
            color = ReaderMuted, fontSize = 12.sp,
        )
        Spacer(Modifier.size(8.dp))
    }
}

@Composable
private fun ReaderCard(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ReaderSurface),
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
private fun ReaderToggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = ReaderText, fontSize = 14.sp)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = ReaderAccent),
        )
    }
}

@Composable
private fun SupertonicDownloadRow(onUseSupertonic: () -> Unit) {
    val context = LocalContext.current
    val state by SupertonicModel.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) {
        SupertonicModel.refreshState(context)
    }
    val totalMb = SupertonicModel.TOTAL_BYTES / (1024 * 1024)
    when (val current = state) {
        is SupertonicModel.State.BelumUnduh -> {
            OutlinedButton(
                onClick = {
                    CoroutineScope(Dispatchers.IO).launch {
                        runCatching { SupertonicModel.download(context) }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Unduh suara Supertonic ($totalMb MB)")
            }
        }
        is SupertonicModel.State.Mengunduh -> {
            val doneMb = current.doneBytes / (1024 * 1024)
            Text(
                "Mengunduh Supertonic ${current.percent}% ($doneMb dari $totalMb MB)",
                color = ReaderMuted, fontSize = 13.sp,
            )
            androidx.compose.material3.LinearProgressIndicator(
                progress = { current.percent / 100f },
                color = ReaderAccent,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is SupertonicModel.State.Siap -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Supertonic siap dipakai", color = ReaderMuted, fontSize = 13.sp)
                OutlinedButton(onClick = {
                    SupertonicModel.delete(context)
                }) {
                    Text("Hapus unduhan")
                }
            }
        }
        is SupertonicModel.State.Gagal -> {
            Text(current.message, color = ReaderAccent, fontSize = 13.sp)
            OutlinedButton(
                onClick = {
                    CoroutineScope(Dispatchers.IO).launch {
                        runCatching { SupertonicModel.download(context) }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Coba unduh lagi")
            }
        }
    }
}
