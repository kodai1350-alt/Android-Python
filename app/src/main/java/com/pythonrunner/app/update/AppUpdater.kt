package com.pythonrunner.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.pythonrunner.app.BuildConfig
import com.pythonrunner.app.files.ImportRecord
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Where the app's own update stands. */
sealed interface AppUpdateState {
    data object Unknown : AppUpdateState
    data object Checking : AppUpdateState
    data object UpToDate : AppUpdateState
    data class Available(val release: Release) : AppUpdateState
    data class Downloading(val release: Release, val percent: Int) : AppUpdateState
    /** Downloaded and checked: Android's installer can put it over this version. */
    data class Ready(val release: Release) : AppUpdateState
    data class Failed(val message: String, val release: Release?) : AppUpdateState
}

/**
 * Updates the app from its GitHub releases: finds a newer version, downloads and checks it, and hands it to
 * Android's installer, which puts it over the installed one. Bots, files and settings stay, as with any app.
 */
object AppUpdater {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Unknown)
    val state: StateFlow<AppUpdateState> = _state
    @Volatile private var checkedAt = 0L

    /** Looks for a newer version. [quietly]: on opening the app, at most every few hours, and failures say nothing. */
    fun check(context: Context, quietly: Boolean) {
        val now = System.currentTimeMillis()
        val busy = _state.value.let { it is AppUpdateState.Checking || it is AppUpdateState.Downloading }
        if (busy || quietly && now - checkedAt < CHECK_EVERY_MILLIS) return
        checkedAt = now
        val app = context.applicationContext
        val before = _state.value
        if (!quietly) _state.value = AppUpdateState.Checking
        scope.launch {
            val found = try {
                val release = Releases.newer(open(Releases.LIST_URL).use { it.inputStream.bufferedReader().readText() }, BuildConfig.VERSION_NAME)
                // A download started meanwhile goes on undisturbed.
                if (_state.value is AppUpdateState.Downloading) return@launch
                folder(app).listFiles().orEmpty().filter { it.name != release?.let(::fileName) }.forEach { it.delete() }
                when {
                    release == null -> AppUpdateState.UpToDate
                    // Downloaded before (Android may have closed the app while asking for the permission).
                    isGood(app, release) -> AppUpdateState.Ready(release)
                    else -> AppUpdateState.Available(release)
                }
            } catch (e: Exception) {
                checkedAt = 0
                if (quietly) before else AppUpdateState.Failed("新しい版を確かめられませんでした。ネットにつながっているか確かめてください", null)
            }
            if (_state.value !is AppUpdateState.Downloading) _state.value = found
        }
    }

    fun download(context: Context, release: Release) {
        if (_state.value is AppUpdateState.Downloading) return
        _state.value = AppUpdateState.Downloading(release, 0)
        val app = context.applicationContext
        scope.launch {
            _state.value = try {
                fetch(app, release)
                if (!isGood(app, release)) {
                    file(app, release).delete()
                    throw IOException("ダウンロードしたファイルが正しくありません")
                }
                AppUpdateState.Ready(release)
            } catch (e: Exception) {
                AppUpdateState.Failed("ダウンロードできませんでした（${e.message ?: e.javaClass.simpleName}）", release)
            }
        }
    }

    /**
     * Opens Android's installer on the downloaded version. False when the person first has to allow this app
     * to install apps: that settings page opens instead, and 更新する is pressed again afterwards.
     */
    fun install(context: Context, release: Release): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file(context, release))
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }

    private fun fetch(app: Context, release: Release) {
        val target = file(app, release)
        val part = File(target.path + ".part")
        folder(app).mkdirs()
        if (folder(app).usableSpace < release.size * 3) throw IOException("空き容量が足りません")
        open(release.url).use { connection ->
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val percent = (done * 100 / release.size.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                        if ((_state.value as? AppUpdateState.Downloading)?.percent != percent) {
                            _state.value = AppUpdateState.Downloading(release, percent)
                        }
                    }
                }
            }
        }
        target.delete()
        if (!part.renameTo(target)) throw IOException("保存できませんでした")
    }

    /** The whole file as published, and really a newer version of this app. (Android checks the signature.) */
    private fun isGood(app: Context, release: Release): Boolean {
        val apk = file(app, release)
        if (!apk.isFile || apk.length() != release.size) return false
        if (release.sha256 != null && ImportRecord.hash(apk) != release.sha256) return false
        val info = app.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return false
        return info.packageName == app.packageName && PackageInfoCompat.getLongVersionCode(info) > BuildConfig.VERSION_CODE
    }

    private fun folder(context: Context) = File(context.cacheDir, "updates")
    private fun fileName(release: Release) = "PythonRunner-${release.tag}.apk"
    private fun file(context: Context, release: Release) = File(folder(context), fileName(release))

    private class Connection(private val http: HttpURLConnection) : AutoCloseable {
        val inputStream get() = http.inputStream
        override fun close() = http.disconnect()
    }

    private fun open(url: String): Connection {
        val http = URL(url).openConnection() as HttpURLConnection
        http.connectTimeout = 15_000
        http.readTimeout = 30_000
        if (http.responseCode != 200) {
            http.disconnect()
            throw IOException("HTTP ${http.responseCode}")
        }
        return Connection(http)
    }

    private const val CHECK_EVERY_MILLIS = 6 * 3_600_000L
}
