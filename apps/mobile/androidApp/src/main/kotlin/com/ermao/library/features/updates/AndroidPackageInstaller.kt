package com.ermao.library.features.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import com.ermao.library.BuildConfig
import com.ermao.library.R
import com.ermao.library.shared.modules.downloads.DownloadByteSinkSession
import com.ermao.library.shared.modules.updates.AndroidArtifact
import com.ermao.library.shared.modules.updates.AndroidPackageClient
import com.ermao.library.shared.modules.updates.AndroidPart
import com.ermao.library.shared.modules.updates.AndroidRelease
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.logging.Logger
import java.util.logging.Level
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

private const val COMPONENTS = "components.properties"

internal class AndroidPackageInstaller(private val context: Context) {
    private val manager get() = context.packageManager
    private val installer get() = manager.packageInstaller
    private val lock = Mutex()

    // Debug, showcase and separate beta builds retain the bundled engines.
    val managed by lazy {
        BuildConfig.BUILD_TYPE == "release" && context.assets.list("")?.contains(COMPONENTS) == true
    }

    fun installed(): Set<AndroidPart> {
        val names = if (managed) manager.getPackageInfo(context.packageName, 0).splitNames.orEmpty() else emptyArray()
        return AndroidPart.entries.filterTo(mutableSetOf()) {
            it != AndroidPart.Base && (!managed || it.key in names)
        }
    }

    suspend fun install(
        client: AndroidPackageClient,
        release: AndroidRelease,
        parts: List<AndroidPart>,
        checkAccount: () -> Unit,
        progress: (Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        require(parts == release.plan(parts.first(), installed(), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
        val update = parts.first() == AndroidPart.Base
        submit(update, checkAccount) { session ->
            var pins = if (update) Properties() else context.assets.open(COMPONENTS).use { input ->
                Properties().apply { load(input) }
            }
            var completed = 0L
            val path = File(context.cacheDir, "android-install")
            check(path.isDirectory || path.mkdir())
            try {
                for (part in parts) {
                    checkAccount()
                    val artifact = release.artifact(part)
                    if (part != AndroidPart.Base) {
                        check(pins.getProperty(part.key) == artifact.sha256) { "Component not pinned by signed base" }
                    }
                    val file = File(path, "${part.key}.apk")
                    client.download(release, part, { PackageFileSink(file, artifact) }) { progress(completed + it) }
                    if (part == AndroidPart.Base) pins = checkUpgrade(file, release)
                    session.openWrite(file.name, 0L, artifact.size).use { target ->
                        file.inputStream().use { input -> input.copyTo(target, 64 * 1024) }
                        session.fsync(target)
                    }
                    check(file.delete())
                    completed += artifact.size
                }
            } finally {
                if (!path.deleteRecursively()) Logger.getLogger("PackageInstaller").warning("Failed to clean staging files")
            }
        }
    }

    suspend fun remove(part: AndroidPart) = withContext(Dispatchers.IO) {
        require(managed && part in installed())
        submit(false, {}) { it.removeSplit(part.key) }
    }

    @Suppress("DEPRECATION")
    private fun checkUpgrade(file: File, release: AndroidRelease): Properties {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val apk = checkNotNull(manager.getPackageArchiveInfo(file.path, flags))
        val current = manager.getPackageInfo(context.packageName, flags)
        fun PackageInfo.certificates() = if (Build.VERSION.SDK_INT >= 28) {
            signingInfo?.apkContentsSigners.orEmpty().toSet()
        } else signatures.orEmpty().toSet()
        val code = if (Build.VERSION.SDK_INT >= 28) apk.longVersionCode else apk.versionCode.toLong()
        check(apk.packageName == context.packageName && apk.versionName == release.version && code == release.code.toLong())
        check(current.certificates().isNotEmpty() && current.certificates() == apk.certificates())
        return ZipFile(file).use { zip ->
            val entry = checkNotNull(zip.getEntry("assets/$COMPONENTS"))
            check(entry.size in 1..1024)
            zip.getInputStream(entry).use { input -> Properties().apply { load(input) } }
        }.also {
            check(it.getProperty("ocr") == release.ocr.sha256 && it.getProperty("translate") == release.translate.sha256)
        }
    }

    private suspend fun submit(
        update: Boolean,
        checkAccount: () -> Unit,
        write: suspend (PackageInstaller.Session) -> Unit,
    ) {
        check(managed && manager.canRequestPackageInstalls() && lock.tryLock())
        try {
            // A process may have died before committing a previous staging session.
            for (old in installer.mySessions.filter { it.appPackageName == context.packageName }) {
                check(!old.isActive && !old.isSealed)
                installer.abandonSession(old.sessionId)
            }
            val mode = if (update) PackageInstaller.SessionParams.MODE_FULL_INSTALL
                else PackageInstaller.SessionParams.MODE_INHERIT_EXISTING
            val params = PackageInstaller.SessionParams(mode).apply { setAppPackageName(context.packageName) }
            val id = installer.createSession(params)
            var submitted = false
            try {
                installer.openSession(id).use { session ->
                    write(session)
                    // A mutable, explicit PendingIntent receives system status and confirmation intent.
                    val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val intent = Intent(context, AndroidInstallResult::class.java)
                    val callback = PendingIntent.getBroadcast(context, id, intent, flags or PendingIntent.FLAG_UPDATE_CURRENT)
                    currentCoroutineContext().ensureActive()
                    checkAccount()
                    session.commit(callback.intentSender)
                    submitted = true
                }
            } finally {
                if (!submitted) installer.abandonSession(id)
            }
        } finally {
            lock.unlock()
        }
    }
}

internal class PackageFileSink(file: File, private val expected: AndroidArtifact) : DownloadByteSinkSession {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val output = FileOutputStream(file)
    private var received = 0L

    override suspend fun write(bytes: ByteArray) {
        received += bytes.size
        check(received <= expected.size)
        digest.update(bytes)
        output.write(bytes)
    }

    override suspend fun commit(expectedTotalBytes: Long): String {
        output.close()
        check(expectedTotalBytes == received && received == expected.size && digest.digest().toHexString() == expected.sha256)
        return expected.sha256
    }

    override suspend fun abort() = output.close()
}

class AndroidInstallResult : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirmation != null) {
                try {
                    context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                } catch (error: android.content.ActivityNotFoundException) {
                    Logger.getLogger("PackageInstaller").log(Level.WARNING, "Cannot launch package confirmation", error)
                }
            }
        }
        val message = when (status) {
            PackageInstaller.STATUS_SUCCESS -> R.string.packages_done
            PackageInstaller.STATUS_FAILURE_ABORTED -> R.string.packages_cancelled
            else -> R.string.packages_install_failed
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
