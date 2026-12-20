package org.mdpeds.logbook.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import org.mdpeds.logbook.BuildConfig
import org.mdpeds.logbook.domain.logic.AppJson
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** A newer release of this app published on GitHub. */
data class AppUpdate(
    val versionName: String,
    val versionCode: Int,
    val notes: String?,
    val downloadUrl: String,
    val sizeBytes: Long,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data class Available(val update: AppUpdate) : UpdateState
    data class Downloading(val update: AppUpdate, val progress: Float?) : UpdateState
    data class ReadyToInstall(val update: AppUpdate, val apk: File) : UpdateState
    data class Failed(val update: AppUpdate, val message: String) : UpdateState
}

@Serializable
internal data class GithubRelease(
    @SerialName("tag_name") val tagName: String,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GithubAsset> = emptyList(),
)

@Serializable
internal data class GithubAsset(
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String,
    val size: Long = 0,
)

/** Pure version arithmetic shared with the Gradle build (MAJOR * 10000 + MINOR * 100 + PATCH). */
object AppVersion {
    private val SEMVER = Regex("^v?(\\d+)\\.(\\d{1,2})\\.(\\d{1,2})(?:[-+].*)?$")

    fun codeOf(versionName: String): Int? {
        val m = SEMVER.matchEntire(versionName.trim()) ?: return null
        val (major, minor, patch) = m.destructured
        return major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()
    }

    /** The newer release for [assetName], or null when [current] is already up to date. */
    internal fun pick(release: GithubRelease, assetName: String, current: Int): AppUpdate? {
        if (release.draft || release.prerelease) return null
        val code = codeOf(release.tagName) ?: return null
        if (code <= current) return null
        val asset = release.assets.firstOrNull { it.name == assetName } ?: return null
        return AppUpdate(release.tagName.removePrefix("v"), code, release.body?.trim()?.ifBlank { null }, asset.downloadUrl, asset.size)
    }
}

/**
 * In-place updates from the project's GitHub releases: no app store, and no need to re-share the APK.
 * Android installs the download over the current app only when it has the same package name and signing key
 * and a higher versionCode, so user data is kept.
 */
@Singleton
class AppUpdater @Inject constructor(@ApplicationContext private val context: Context, http: OkHttpClient) {
    private val client = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val enabled: Boolean get() = BuildConfig.UPDATE_REPO.isNotBlank()
    val currentVersion: String get() = BuildConfig.VERSION_NAME
    private var checkedThisSession = false

    /** Asks GitHub for the latest release. Returns the update, or null when already up to date. */
    suspend fun check(): AppUpdate? {
        if (!enabled) return null
        val update = withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .build()
            client.newCall(request).execute().use { r ->
                if (r.code == 404) return@withContext null // no release published yet
                if (!r.isSuccessful) throw IOException("Update server returned ${r.code}")
                val release = AppJson.decodeFromString(GithubRelease.serializer(), r.body?.string() ?: throw IOException("Empty response"))
                AppVersion.pick(release, BuildConfig.UPDATE_ASSET, BuildConfig.VERSION_CODE)
            }
        }
        checkedThisSession = true
        val current = _state.value
        if (update != null && current !is UpdateState.Downloading && current !is UpdateState.ReadyToInstall) {
            _state.value = UpdateState.Available(update)
        }
        return update
    }

    /** Silent check once per app start; network problems are ignored. */
    suspend fun checkOnStart() {
        if (checkedThisSession || BuildConfig.DEBUG) return
        runCatching { check() }
    }

    fun dismiss() {
        if (_state.value !is UpdateState.Downloading) _state.value = UpdateState.Idle
    }

    suspend fun download(update: AppUpdate) {
        _state.value = UpdateState.Downloading(update, null)
        _state.value = try {
            val apk = withContext(Dispatchers.IO) { fetch(update) }
            UpdateState.ReadyToInstall(update, apk)
        } catch (e: Exception) {
            UpdateState.Failed(update, e.message ?: "Download failed")
        }
    }

    private fun fetch(update: AppUpdate): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "PGLogbook-${update.versionName}.apk")
        val partial = File(dir, "${target.name}.part")
        client.newCall(Request.Builder().url(update.downloadUrl).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Download failed (${r.code})")
            val body = r.body ?: throw IOException("Empty download")
            val total = body.contentLength().takeIf { it > 0 } ?: update.sizeBytes.takeIf { it > 0 }
            body.byteStream().use { input ->
                partial.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total != null) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                _state.value = UpdateState.Downloading(update, done.toFloat() / total)
                            }
                        }
                    }
                }
            }
        }
        verify(partial)
        if (!partial.renameTo(target)) throw IOException("Could not save the update")
        return target
    }

    /** Refuses anything that is not a newer build of this very app. */
    private fun verify(apk: File) {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION") pm.getPackageArchiveInfo(apk.path, 0)
        }
        if (info == null) throw IOException("The downloaded file is not a valid app package")
        if (info.packageName != context.packageName) throw IOException("The downloaded app does not match this app")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        if (code <= BuildConfig.VERSION_CODE) throw IOException("The downloaded app is not newer than this one")
    }

    /** Android 8+ asks the user once to allow this app to install updates. */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    fun installIntent(apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
