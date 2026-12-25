package id.sentika.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.abs

private const val TAG = "Sentika"

data class UpdateInfo(
    val version: String,
    val apkUrl: String,
    val apkName: String,
    val sizeBytes: Long,
    val sha256: String?,
)

/** Bandingkan SemVer numerik: >0 bila a lebih baru dari b. Murni, di-unit-test. */
fun compareSemVer(a: String, b: String): Int {
    fun parts(v: String) = v.trim().removePrefix("v").split(".")
        .map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
    val pa = parts(a)
    val pb = parts(b)
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val d = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
        if (d != 0) return d
    }
    return 0
}

object Updater {
    private const val RELEASES_URL =
        "https://api.github.com/repos/Sahalarbani/sentika/releases/latest"

    /**
     * Cek rilis terbaru. Null HANYA bila tidak ada yang lebih baru;
     * kegagalan jaringan/HTTP melempar exception supaya tidak dikira
     * "sudah versi terbaru" (kegagalan tidak boleh diam).
     */
    fun checkLatest(currentVersion: String): UpdateInfo? {
        val conn = URL(RELEASES_URL).openConnection() as HttpURLConnection
        try {
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "Sentika")
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            if (conn.responseCode != 200) {
                throw IllegalStateException("Cek update gagal: HTTP ${conn.responseCode}")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = json.optString("tag_name")
            if (tag.isBlank() || compareSemVer(tag, currentVersion) <= 0) return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                if (name.endsWith(".apk")) {
                    val digest = asset.optString("digest")
                    return UpdateInfo(
                        version = tag.removePrefix("v"),
                        apkUrl = asset.optString("browser_download_url"),
                        apkName = name,
                        sizeBytes = asset.optLong("size"),
                        sha256 = digest.removePrefix("sha256:").ifBlank { null }
                            ?.takeIf { digest.startsWith("sha256:") },
                    )
                }
            }
            Log.w(TAG, "rilis $tag tidak punya aset APK")
            return null
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Unduh APK ke cache (.part dulu, buffer 64 KB), verifikasi ukuran,
     * digest, package, versi, dan signature. Mengembalikan file siap
     * install, atau melempar IllegalStateException jujur. File .part
     * dibuang bila unduhan/verifikasi gagal.
     */
    fun downloadAndVerify(
        context: Context, info: UpdateInfo, onProgress: (Int) -> Unit,
    ): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val part = File(dir, info.apkName + ".part")
        try {
            val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "Sentika")
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Unduhan gagal: HTTP ${conn.responseCode}")
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }
            verifyDownloaded(context, part, info)
            val target = File(dir, info.apkName)
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return target
        } catch (e: Exception) {
            part.delete()
            Log.e(TAG, "unduh/verifikasi update gagal", e)
            throw e
        }
    }

    private fun verifyDownloaded(context: Context, apk: File, info: UpdateInfo) {
        // Lapis 1: ukuran fisik + kecocokan persis dengan aset rilis.
        if (!apk.exists() || apk.length() < 500_000L) {
            throw IllegalStateException("File APK terlalu kecil, unduhan dibuang.")
        }
        if (info.sizeBytes > 0L && abs(apk.length() - info.sizeBytes) > 2_048L) {
            throw IllegalStateException("Ukuran APK tidak cocok dengan rilis, unduhan dibuang.")
        }
        // Lapis 2: digest SHA-256 dari GitHub bila tersedia.
        if (info.sha256 != null) {
            val digest = MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(info.sha256, ignoreCase = true)) {
                throw IllegalStateException("Digest APK tidak cocok, unduhan dibuang.")
            }
        }
        // Lapis 3+4: arsip terbaca, package sama, versi lebih baru, signature sama.
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_ACTIVITIES
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IllegalStateException("File APK tidak valid.")
        if (archive.packageName != context.packageName) {
            throw IllegalStateException("Package APK tidak cocok: ${archive.packageName}")
        }
        val installed = pm.getPackageInfo(context.packageName, flags)
        val archiveCode = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode
            else @Suppress("DEPRECATION") archive.versionCode.toLong()
        val installedCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode
            else @Suppress("DEPRECATION") installed.versionCode.toLong()
        if (archiveCode <= installedCode) {
            throw IllegalStateException("Versi APK tidak lebih baru dari yang terpasang.")
        }
        val newCerts = archive.signingInfo?.apkContentsSigners
            ?.map { it.toByteArray().toList() }?.toSet().orEmpty()
        val oldCerts = installed.signingInfo?.apkContentsSigners
            ?.map { it.toByteArray().toList() }?.toSet().orEmpty()
        if (newCerts.isEmpty() || newCerts != oldCerts) {
            throw IllegalStateException("Signature APK berbeda dari aplikasi terpasang.")
        }
    }

    fun install(context: Context, apk: File) {
        if (Build.VERSION.SDK_INT >= 26 &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settings = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settings)
            throw IllegalStateException(
                "Izinkan Sentika memasang aplikasi dulu, lalu ketuk Pasang lagi."
            )
        }
        val uri = FileProvider.getUriForFile(
            context, "id.sentika.app.fileprovider", apk,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
