package com.nyno.playmask

import android.Manifest
import android.app.Activity
import android.app.LocaleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.util.DisplayMetrics
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

private const val GITHUB_OWNER = "Nyno3D"
private const val GITHUB_REPO = "PlayMask"
private const val GITHUB_URL = "https://github.com/Nyno3D/PlayMask"
private const val INSTAGRAM_URL = "https://instagram.com/nyno_3d"

private const val PREFS_NAME = "playmask_prefs"
private const val KEY_ALLOW_DOWNGRADE = "allow_downgrade"
private const val KEY_BYPASS_LOW_SDK = "bypass_low_sdk"
private const val KEY_GRANT_PERMS = "grant_perms"
private const val KEY_AUTO_OPEN_WITH = "auto_open_with"
private const val KEY_AMOLED_BLACK = "amoled_black"
private const val KEY_AUTO_CHECK_OTA = "auto_check_ota"
private const val KEY_APP_LOCALE = "app_locale_tag"
private const val KEY_HISTORY = "install_history"

data class LanguageOption(val tag: String, val nativeLabel: String)

private val SUPPORTED_LANGUAGES = listOf(
    LanguageOption("", ""),
    LanguageOption("en-US", "English (US)"),
    LanguageOption("it-IT", "Italiano (Italia)"),
    LanguageOption("es-ES", "Español (España)"),
    LanguageOption("fr-FR", "Français (France)"),
    LanguageOption("de-DE", "Deutsch (Deutschland)"),
    LanguageOption("pt-BR", "Português (Brasil)")
)

data class IncomingFile(val uri: Uri, val name: String)

data class AppPreferences(
    val allowDowngrade: Boolean = false,
    val bypassLowTargetSdk: Boolean = false,
    val grantAllPermissions: Boolean = false,
    val autoInstallOnOpenWith: Boolean = false,
    val amoledBlack: Boolean = false,
    val autoCheckOta: Boolean = true
)

data class OtaReleaseInfo(
    val tagName: String,
    val versionName: String,
    val changelog: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkSizeBytes: Long
)

enum class InstallRelation {
    NEW_INSTALL, UPDATE, DOWNGRADE, REINSTALL
}

enum class BundleComponentType {
    BASE, ARCHITECTURE, LANGUAGE, DENSITY, FEATURE, OBB
}

data class BundleComponent(
    val id: String,
    val file: File,
    val type: BundleComponentType,
    val displayName: String,
    val subLabel: String,
    val sizeBytes: Long,
    val required: Boolean,
    val defaultSelected: Boolean
)

data class StagedPackage(
    val stagingDir: File,
    val components: List<BundleComponent>,
    val detectedAbi: String?,
    val appLabel: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val installedVersionName: String?,
    val installedVersionCode: Long?,
    val relation: InstallRelation,
    val appIcon: ImageBitmap?
)

data class InstallOutcome(
    val packageName: String?,
    val appLabel: String,
    val versionName: String,
    val verifiedInstaller: String?
)

data class HistoryEntry(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val timestamp: Long,
    val installer: String?
)

class MainActivity : ComponentActivity() {

    private val SHIZUKU_REQ_CODE = 1001
    private var installService: IInstallService? = null

    private val shizukuReadyState = mutableStateOf(false)
    private val shizukuRunningState = mutableStateOf(false)
    private val incomingFileState = mutableStateOf<IncomingFile?>(null)
    private val startupErrorState = mutableStateOf<String?>(null)

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, InstallUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("installer_service")
            .debuggable(false)
            .version(3)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                installService = IInstallService.Stub.asInterface(binder)
                shizukuReadyState.value = true
                startupErrorState.value = null
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            installService = null
            shizukuReadyState.value = false
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
        if (reqCode == SHIZUKU_REQ_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
            bindShizukuService()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshShizukuState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shizukuRunningState.value = false
        shizukuReadyState.value = false
        installService = null
    }

    override fun attachBaseContext(newBase: Context) {
        val savedTag = newBase.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_LOCALE, "")
            .orEmpty()
        if (savedTag.isBlank()) {
            super.attachBaseContext(newBase)
        } else {
            val locale = Locale.forLanguageTag(savedTag)
            Locale.setDefault(locale)
            val config = Configuration(newBase.resources.configuration)
            config.setLocales(LocaleList(locale))
            super.attachBaseContext(newBase.createConfigurationContext(config))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        cleanStaleCacheAsync()

        try {
            handleIncomingIntent(intent)
        } catch (e: Throwable) {
            startupErrorState.value = getString(R.string.err_open_file, e.message ?: "")
        }

        try {
            Shizuku.addRequestPermissionResultListener(permissionListener)
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            refreshShizukuState()
        } catch (e: Throwable) {
            startupErrorState.value = "Shizuku (${e.javaClass.simpleName}): ${e.message}"
        }

        setContent {
            val prefs = remember { loadPreferences() }
            var currentPrefs by remember { mutableStateOf(prefs) }
            var currentLocaleTag by remember { mutableStateOf(getSavedLocaleTag(this)) }

            MaterialYouTheme(amoledBlack = currentPrefs.amoledBlack) {
                PlayMaskScreen(
                    shizukuRunning = shizukuRunningState.value,
                    shizukuReady = shizukuReadyState.value,
                    incomingFile = incomingFileState.value,
                    startupError = startupErrorState.value,
                    prefs = currentPrefs,
                    currentLocaleTag = currentLocaleTag,
                    onSelectLanguage = { newTag ->
                        currentLocaleTag = newTag
                        applyAppLanguage(this, newTag)
                    },
                    onUpdatePrefs = { updated ->
                        currentPrefs = updated
                        savePreferences(updated)
                    },
                    onConsumeIncomingFile = { incomingFileState.value = null },
                    onRequestShizuku = { requestShizukuPermission() },
                    onPreparePackage = { uri, onProgress -> preparePackage(uri, onProgress) },
                    onCommitStaged = { staged, activePrefs, selectedIds, onProgress ->
                        installStagedPackage(staged, activePrefs, selectedIds, onProgress)
                    },
                    onCheckOta = { checkLatestGithubRelease() },
                    onDownloadAndInstallOta = { release, onProgress ->
                        downloadAndInstallOtaUpdate(release, onProgress)
                    },
                    onLaunchApp = { pkg ->
                        try {
                            packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) }
                        } catch (e: Throwable) {
                            startupErrorState.value = getString(R.string.err_launch_app, pkg, e.message ?: "")
                        }
                    },
                    onUninstallApp = { pkg ->
                        try {
                            val delIntent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
                            startActivity(delIntent)
                        } catch (_: Throwable) {}
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        try {
            handleIncomingIntent(intent)
        } catch (e: Throwable) {
            startupErrorState.value = getString(R.string.err_new_intent, e.message ?: "")
        }
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(permissionListener)
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            if (shizukuReadyState.value) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun cleanStaleCacheAsync() {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                cacheDir.listFiles()?.forEach { child ->
                    if (child.name.startsWith("playmask_")) {
                        child.deleteRecursively()
                    }
                }
            }
        }
    }

    private fun loadPreferences(): AppPreferences {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AppPreferences(
            allowDowngrade = sp.getBoolean(KEY_ALLOW_DOWNGRADE, false),
            bypassLowTargetSdk = sp.getBoolean(KEY_BYPASS_LOW_SDK, false),
            grantAllPermissions = sp.getBoolean(KEY_GRANT_PERMS, false),
            autoInstallOnOpenWith = sp.getBoolean(KEY_AUTO_OPEN_WITH, false),
            amoledBlack = sp.getBoolean(KEY_AMOLED_BLACK, false),
            autoCheckOta = sp.getBoolean(KEY_AUTO_CHECK_OTA, true)
        )
    }

    private fun savePreferences(prefs: AppPreferences) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ALLOW_DOWNGRADE, prefs.allowDowngrade)
            .putBoolean(KEY_BYPASS_LOW_SDK, prefs.bypassLowTargetSdk)
            .putBoolean(KEY_GRANT_PERMS, prefs.grantAllPermissions)
            .putBoolean(KEY_AUTO_OPEN_WITH, prefs.autoInstallOnOpenWith)
            .putBoolean(KEY_AMOLED_BLACK, prefs.amoledBlack)
            .putBoolean(KEY_AUTO_CHECK_OTA, prefs.autoCheckOta)
            .apply()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) {
            incomingFileState.value = IncomingFile(uri, getFileName(uri))
        }
    }

    private fun refreshShizukuState() {
        try {
            val alive = Shizuku.pingBinder()
            shizukuRunningState.value = alive
            if (alive) {
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    bindShizukuService()
                } else {
                    Shizuku.requestPermission(SHIZUKU_REQ_CODE)
                }
            }
        } catch (e: Throwable) {
            startupErrorState.value = getString(R.string.err_check_shizuku, e.message ?: "")
        }
    }

    private fun requestShizukuPermission() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    bindShizukuService()
                } else {
                    Shizuku.requestPermission(SHIZUKU_REQ_CODE)
                }
            }
        } catch (e: Throwable) {
            startupErrorState.value = getString(R.string.err_perm_shizuku, e.message ?: "")
        }
    }

    private fun bindShizukuService() {
        try {
            if (installService == null) {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            }
        } catch (e: Throwable) {
            startupErrorState.value = getString(R.string.err_bind_service, e.message ?: "")
        }
    }

    private suspend fun checkLatestGithubRelease(): Result<OtaReleaseInfo?> = withContext(Dispatchers.IO) {
        try {
            val apiUrl = URL("https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest")
            val conn = (apiUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "PlayMask-Android-Updater")
            }

            val code = conn.responseCode
            if (code == 404) {
                return@withContext Result.success(null)
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("HTTP $code"))
            }

            val bodyText = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(bodyText)

            val tagName = json.optString("tag_name", "").trim()
            val cleanRemoteVersion = tagName.removePrefix("v").removePrefix("V")
            val changelog = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", "$GITHUB_URL/releases")

            var apkUrl: String? = null
            var apkSize = 0L
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val assetName = asset.optString("name", "")
                    if (assetName.lowercase().endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url", "").takeIf { it.isNotBlank() }
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
            }

            val currentVersion = runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
            }.getOrDefault("1.0.0")

            if (cleanRemoteVersion.isNotBlank() && isNewerVersion(cleanRemoteVersion, currentVersion)) {
                Result.success(
                    OtaReleaseInfo(
                        tagName = tagName,
                        versionName = cleanRemoteVersion,
                        changelog = changelog,
                        htmlUrl = htmlUrl,
                        apkDownloadUrl = apkUrl,
                        apkSizeBytes = apkSize
                    )
                )
            } else {
                Result.success(null)
            }
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private suspend fun downloadAndInstallOtaUpdate(
        release: OtaReleaseInfo,
        onProgress: (String, Float?) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val downloadUrl = release.apkDownloadUrl
        val service = installService
        if (downloadUrl.isNullOrBlank() || service == null) {
            withContext(Dispatchers.Main) {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
                }
            }
            return@withContext Result.success(Unit)
        }

        val otaFile = File(cacheDir, "playmask_ota_${System.currentTimeMillis()}.apk")
        var sessionId = -1
        try {
            onProgress(getString(R.string.ota_downloading, 0), 0f)
            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "PlayMask-Android-Updater")
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSizeBytes
            conn.inputStream.use { input ->
                FileOutputStream(otaFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0) {
                            val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onProgress(
                                    getString(R.string.ota_downloading, pct),
                                    (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) * 0.8f
                                )
                            }
                        }
                    }
                    output.flush()
                }
            }

            validateApkFile(otaFile)

            onProgress(getString(R.string.ota_installing), 0.85f)
            sessionId = service.createSession("com.android.vending", true, false, false)
            if (sessionId < 0) {
                throw IllegalStateException(getString(R.string.err_create_session))
            }

            val pfd = ParcelFileDescriptor.open(otaFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val writeResult = pfd.use {
                service.writeApk(sessionId, "base.apk", otaFile.length(), it)
            }
            if (!writeResult.startsWith("Success")) {
                throw IllegalStateException(getString(R.string.err_write_apk, otaFile.name, writeResult))
            }

            onProgress(getString(R.string.prog_committing), 0.95f)
            val commitResult = service.commitSession(sessionId)
            if (!commitResult.startsWith("Success")) {
                throw IllegalStateException(getString(R.string.err_commit_failed, commitResult))
            }

            Result.success(Unit)
        } catch (e: Throwable) {
            if (sessionId >= 0) {
                try { service.abandonSession(sessionId) } catch (_: Throwable) {}
            }
            Result.failure(e)
        } finally {
            otaFile.delete()
        }
    }

    private suspend fun preparePackage(
        uri: Uri,
        onProgress: (String, Float?) -> Unit
    ): Result<StagedPackage> = withContext(Dispatchers.IO) {
        val tempDir = File(cacheDir, "playmask_${System.currentTimeMillis()}")
        try {
            val fileName = getFileName(uri)
            val sourceSize = getFileSize(uri)
            tempDir.mkdirs()

            if (fileName.lowercase().endsWith(".apk")) {
                onProgress(
                    if (sourceSize > 0L) getString(R.string.prog_preparing_pct, fileName, 0)
                    else getString(R.string.prog_preparing, fileName),
                    if (sourceSize > 0L) 0f else null
                )
                val outApk = File(tempDir, "base.apk")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outApk).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var copied = 0L
                        var lastPct = -1
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            copied += read
                            if (sourceSize > 0L) {
                                val pct = ((copied * 90) / sourceSize).toInt().coerceIn(0, 90)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(
                                        getString(R.string.prog_preparing_pct, fileName, pct),
                                        pct / 100f
                                    )
                                }
                            }
                        }
                        output.flush()
                    }
                } ?: throw IllegalStateException(getString(R.string.err_read_file))
                validateApkFile(outApk)

                onProgress(getString(R.string.prog_inspecting, fileName), 0.95f)
                val meta = inspectBaseApkMetadata(outApk, fileName)
                val baseComponent = BundleComponent(
                    id = "apk_base",
                    file = outApk,
                    type = BundleComponentType.BASE,
                    displayName = "base.apk",
                    subLabel = meta.packageName,
                    sizeBytes = outApk.length(),
                    required = true,
                    defaultSelected = true
                )

                return@withContext Result.success(
                    StagedPackage(
                        stagingDir = tempDir,
                        components = listOf(baseComponent),
                        detectedAbi = null,
                        appLabel = meta.appLabel,
                        packageName = meta.packageName,
                        versionName = meta.versionName,
                        versionCode = meta.versionCode,
                        installedVersionName = meta.installedVersionName,
                        installedVersionCode = meta.installedVersionCode,
                        relation = meta.relation,
                        appIcon = meta.appIcon
                    )
                )
            }

            val extracted = extractArchiveContents(uri, tempDir, fileName, sourceSize, onProgress)
            val allApks = extracted.first
            val allObbs = extracted.second

            if (allApks.isEmpty()) {
                throw IllegalStateException(getString(R.string.err_no_valid_apk))
            }

            onProgress(getString(R.string.prog_inspecting, fileName), 0.96f)
            val baseSplitRegex = Regex("""(?i)^base-[a-z0-9_-]+\.apk$""")
            val baseApk = allApks.firstOrNull {
                !it.name.startsWith("split_", ignoreCase = true) &&
                        !it.name.startsWith("config.", ignoreCase = true) &&
                        !baseSplitRegex.matches(it.name)
            } ?: allApks.first()

            val meta = inspectBaseApkMetadata(baseApk, fileName)

            val knownAbis = setOf("arm64_v8a", "armeabi_v7a", "armeabi", "x86_64", "x86", "mips", "mips64")
            val knownDensities = setOf("ldpi", "mdpi", "tvdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi", "nodpi", "anydpi")
            val supportedAbis = Build.SUPPORTED_ABIS.map { it.lowercase().replace("-", "_") }

            val splitQualifiers = allApks.associateWith { file ->
                if (file == baseApk) null else extractSplitQualifier(file.name)
            }

            val availableAbis = splitQualifiers.values.mapNotNull { q ->
                val norm = q?.lowercase()?.replace("-", "_")
                if (norm != null && norm in knownAbis) norm else null
            }.toSet()

            val targetAbi = supportedAbis.firstOrNull { it in availableAbis }
            if (availableAbis.isNotEmpty() && targetAbi == null) {
                throw IllegalStateException(
                    getString(R.string.err_unsupported_abi, availableAbis.toString(), supportedAbis.toString())
                )
            }

            val preferredLangCodes = getPreferredUserLanguages()
            val targetDensityBucket = detectDeviceDensityBucket()

            val densityQualifiersInBundle = splitQualifiers.values.mapNotNull { q ->
                val lower = q?.lowercase()
                if (lower != null && lower in knownDensities && lower != "nodpi" && lower != "anydpi") lower else null
            }.toSet()
            val densityOrder = listOf("xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "tvdpi", "mdpi", "ldpi")
            val fallbackDensity = if (targetDensityBucket in densityQualifiersInBundle) {
                targetDensityBucket
            } else {
                densityOrder.firstOrNull { it in densityQualifiersInBundle }
            }

            val components = mutableListOf<BundleComponent>()
            components.add(
                BundleComponent(
                    id = "apk_0_${baseApk.name}",
                    file = baseApk,
                    type = BundleComponentType.BASE,
                    displayName = baseApk.name,
                    subLabel = meta.packageName,
                    sizeBytes = baseApk.length(),
                    required = true,
                    defaultSelected = true
                )
            )

            allApks.forEachIndexed { idx, file ->
                if (file == baseApk) return@forEachIndexed
                val qualifier = splitQualifiers[file]
                val normalizedAbi = qualifier?.lowercase()?.replace("-", "_")
                val lowerQualifier = qualifier?.lowercase()

                when {
                    normalizedAbi != null && normalizedAbi in knownAbis -> {
                        if (normalizedAbi == targetAbi) {
                            components.add(
                                BundleComponent(
                                    id = "apk_${idx + 1}_${file.name}",
                                    file = file,
                                    type = BundleComponentType.ARCHITECTURE,
                                    displayName = qualifier.replace('_', '-'),
                                    subLabel = file.name,
                                    sizeBytes = file.length(),
                                    required = true,
                                    defaultSelected = true
                                )
                            )
                        } else {
                            file.delete()
                        }
                    }
                    lowerQualifier != null && lowerQualifier in knownDensities -> {
                        val isRecommendedDensity = lowerQualifier == "nodpi" ||
                                lowerQualifier == "anydpi" ||
                                lowerQualifier == fallbackDensity
                        components.add(
                            BundleComponent(
                                id = "apk_${idx + 1}_${file.name}",
                                file = file,
                                type = BundleComponentType.DENSITY,
                                displayName = qualifier.uppercase(Locale.ROOT),
                                subLabel = file.name,
                                sizeBytes = file.length(),
                                required = false,
                                defaultSelected = isRecommendedDensity
                            )
                        )
                    }
                    qualifier != null && isLanguageQualifier(qualifier) -> {
                        val bcpTag = normalizeLanguageTag(qualifier)
                        val locale = Locale.forLanguageTag(bcpTag)
                        val langTitle = locale.getDisplayName(Locale.getDefault())
                            .replaceFirstChar { ch ->
                                if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
                            }
                        val isUserLang = locale.language.lowercase() in preferredLangCodes
                        components.add(
                            BundleComponent(
                                id = "apk_${idx + 1}_${file.name}",
                                file = file,
                                type = BundleComponentType.LANGUAGE,
                                displayName = langTitle,
                                subLabel = "$bcpTag • ${file.name}",
                                sizeBytes = file.length(),
                                required = false,
                                defaultSelected = isUserLang
                            )
                        )
                    }
                    else -> {
                        components.add(
                            BundleComponent(
                                id = "apk_${idx + 1}_${file.name}",
                                file = file,
                                type = BundleComponentType.FEATURE,
                                displayName = file.name,
                                subLabel = "Split APK",
                                sizeBytes = file.length(),
                                required = false,
                                defaultSelected = true
                            )
                        )
                    }
                }
            }

            val languageComponents = components.filter { it.type == BundleComponentType.LANGUAGE }
            if (languageComponents.isNotEmpty() && languageComponents.none { it.defaultSelected }) {
                val englishIdx = components.indexOfFirst {
                    it.type == BundleComponentType.LANGUAGE &&
                            it.subLabel.startsWith("en", ignoreCase = true)
                }
                val fallbackIdx = if (englishIdx >= 0) englishIdx else components.indexOfFirst {
                    it.type == BundleComponentType.LANGUAGE
                }
                if (fallbackIdx >= 0) {
                    components[fallbackIdx] = components[fallbackIdx].copy(defaultSelected = true)
                }
            }

            allObbs.forEachIndexed { idx, obb ->
                components.add(
                    BundleComponent(
                        id = "obb_${idx}_${obb.name}",
                        file = obb,
                        type = BundleComponentType.OBB,
                        displayName = obb.name,
                        subLabel = "Android/obb/${meta.packageName}",
                        sizeBytes = obb.length(),
                        required = false,
                        defaultSelected = true
                    )
                )
            }

            Result.success(
                StagedPackage(
                    stagingDir = tempDir,
                    components = components,
                    detectedAbi = targetAbi?.replace('_', '-'),
                    appLabel = meta.appLabel,
                    packageName = meta.packageName,
                    versionName = meta.versionName,
                    versionCode = meta.versionCode,
                    installedVersionName = meta.installedVersionName,
                    installedVersionCode = meta.installedVersionCode,
                    relation = meta.relation,
                    appIcon = meta.appIcon
                )
            )
        } catch (e: Throwable) {
            tempDir.deleteRecursively()
            Result.failure(e)
        }
    }

    private data class ArchiveMetadata(
        val appLabel: String,
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val installedVersionName: String?,
        val installedVersionCode: Long?,
        val relation: InstallRelation,
        val appIcon: ImageBitmap?
    )

    private fun inspectBaseApkMetadata(baseApk: File, fallbackName: String): ArchiveMetadata {
        @Suppress("DEPRECATION")
        val archiveInfo = packageManager.getPackageArchiveInfo(baseApk.absolutePath, 0)
        val pkgName = archiveInfo?.packageName ?: fallbackName.substringBeforeLast('.')
        val archiveVersionName = archiveInfo?.versionName ?: "1.0"
        val archiveVersionCode = if (archiveInfo != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) archiveInfo.longVersionCode
            else @Suppress("DEPRECATION") archiveInfo.versionCode.toLong()
        } else 0L

        var appLabel = pkgName
        var appIcon: ImageBitmap? = null
        archiveInfo?.applicationInfo?.let { appInfo ->
            appInfo.sourceDir = baseApk.absolutePath
            appInfo.publicSourceDir = baseApk.absolutePath
            appLabel = appInfo.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: pkgName
            appIcon = runCatching { drawableToImageBitmap(appInfo.loadIcon(packageManager)) }.getOrNull()
        }

        val installedInfo = runCatching {
            packageManager.getPackageInfo(pkgName, 0)
        }.getOrNull()

        val installedVersionName = installedInfo?.versionName
        val installedVersionCode = installedInfo?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode
            else @Suppress("DEPRECATION") it.versionCode.toLong()
        }

        val relation = when {
            installedVersionCode == null -> InstallRelation.NEW_INSTALL
            archiveVersionCode > installedVersionCode -> InstallRelation.UPDATE
            archiveVersionCode < installedVersionCode -> InstallRelation.DOWNGRADE
            else -> InstallRelation.REINSTALL
        }

        return ArchiveMetadata(
            appLabel = appLabel,
            packageName = pkgName,
            versionName = archiveVersionName,
            versionCode = archiveVersionCode,
            installedVersionName = installedVersionName,
            installedVersionCode = installedVersionCode,
            relation = relation,
            appIcon = appIcon
        )
    }

    private fun extractSplitQualifier(fileName: String): String? {
        val configMatch = Regex("""(?i)(?:^|[._-])config[._-]([a-z0-9_-]+)\.apk$""").find(fileName)
        if (configMatch != null) return configMatch.groupValues[1]
        val baseMatch = Regex("""(?i)^base-([a-z0-9_-]+)\.apk$""").find(fileName)
        if (baseMatch != null) return baseMatch.groupValues[1]
        return null
    }

    private fun normalizeLanguageTag(qualifier: String): String {
        return qualifier.replace(Regex("""(?i)[_-]r([a-z]{2})$"""), "-$1")
    }

    private fun isLanguageQualifier(qualifier: String): Boolean {
        val bcp = normalizeLanguageTag(qualifier)
        val primary = bcp.substringBefore('-')
        if (!primary.matches(Regex("""^[a-zA-Z]{2,3}$"""))) return false
        val locale = Locale.forLanguageTag(bcp)
        val display = locale.displayLanguage
        return locale.language.isNotEmpty() &&
                display.isNotBlank() &&
                !display.equals(bcp, ignoreCase = true) &&
                !display.equals(primary, ignoreCase = true)
    }

    private fun getPreferredUserLanguages(): Set<String> {
        val codes = mutableSetOf<String>()
        codes.add(Locale.getDefault().language.lowercase())
        val sysLocales = LocaleList.getDefault()
        for (i in 0 until sysLocales.size()) {
            val lang = sysLocales.get(i)?.language?.lowercase()
            if (!lang.isNullOrBlank()) codes.add(lang)
        }
        return codes
    }

    private fun detectDeviceDensityBucket(): String {
        val dpi = resources.displayMetrics.densityDpi
        return when {
            dpi <= DisplayMetrics.DENSITY_LOW -> "ldpi"
            dpi <= DisplayMetrics.DENSITY_MEDIUM -> "mdpi"
            dpi <= DisplayMetrics.DENSITY_TV -> "tvdpi"
            dpi <= DisplayMetrics.DENSITY_HIGH -> "hdpi"
            dpi <= DisplayMetrics.DENSITY_XHIGH -> "xhdpi"
            dpi <= DisplayMetrics.DENSITY_XXHIGH -> "xxhdpi"
            else -> "xxxhdpi"
        }
    }

    private suspend fun installStagedPackage(
        staged: StagedPackage,
        prefs: AppPreferences,
        selectedIds: Set<String>?,
        onProgress: (String, Float?) -> Unit
    ): Result<InstallOutcome> = withContext(Dispatchers.IO) {
        val service = installService
            ?: run {
                staged.stagingDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException(getString(R.string.err_shizuku_disconnected)))
            }

        val activeComponents = staged.components.filter { comp ->
            comp.required || if (selectedIds != null) comp.id in selectedIds else comp.defaultSelected
        }
        val apkFiles = activeComponents.filter { it.type != BundleComponentType.OBB }.map { it.file }
        val obbFiles = activeComponents.filter { it.type == BundleComponentType.OBB }.map { it.file }

        var sessionId = -1
        try {
            onProgress(getString(R.string.prog_creating_session), 0.1f)
            sessionId = service.createSession(
                "com.android.vending",
                prefs.allowDowngrade,
                prefs.bypassLowTargetSdk,
                prefs.grantAllPermissions
            )
            if (sessionId < 0) {
                return@withContext Result.failure(IllegalStateException(getString(R.string.err_create_session)))
            }

            val totalSteps = apkFiles.size + obbFiles.size
            var completedSteps = 0

            apkFiles.forEachIndexed { index, apk ->
                val progress = 0.15f + (0.75f * (completedSteps.toFloat() / totalSteps.coerceAtLeast(1)))
                onProgress(
                    getString(R.string.prog_installing_part, index + 1, apkFiles.size, apk.name),
                    progress
                )

                val pfd = ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY)
                val writeResult = pfd.use {
                    service.writeApk(sessionId, "split_$index.apk", apk.length(), it)
                }
                if (!writeResult.startsWith("Success")) {
                    throw IllegalStateException(getString(R.string.err_write_apk, apk.name, writeResult))
                }
                completedSteps++
            }

            obbFiles.forEachIndexed { index, obb ->
                val progress = 0.15f + (0.75f * (completedSteps.toFloat() / totalSteps.coerceAtLeast(1)))
                onProgress(
                    getString(R.string.prog_copying_obb, index + 1, obbFiles.size, obb.name),
                    progress
                )

                val pfd = ParcelFileDescriptor.open(obb, ParcelFileDescriptor.MODE_READ_ONLY)
                val obbResult = pfd.use {
                    service.installObb(staged.packageName, obb.name, obb.length(), it)
                }
                if (!obbResult.startsWith("Success")) {
                    throw IllegalStateException(getString(R.string.err_obb_copy, obb.name, obbResult))
                }
                completedSteps++
            }

            onProgress(getString(R.string.prog_committing), 0.95f)
            val commitResult = service.commitSession(sessionId)
            if (!commitResult.startsWith("Success")) {
                throw IllegalStateException(getString(R.string.err_commit_failed, commitResult))
            }

            val verifiedInstaller = getActualInstallerPackage(staged.packageName)
            onProgress(getString(R.string.prog_finished), 1f)

            Result.success(
                InstallOutcome(
                    packageName = staged.packageName,
                    appLabel = staged.appLabel,
                    versionName = staged.versionName,
                    verifiedInstaller = verifiedInstaller
                )
            )
        } catch (e: Throwable) {
            if (sessionId >= 0) {
                try { service.abandonSession(sessionId) } catch (_: Throwable) {}
            }
            Result.failure(e)
        } finally {
            staged.stagingDir.deleteRecursively()
        }
    }

    private fun getActualInstallerPackage(packageName: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                packageManager.getInstallSourceInfo(packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                packageManager.getInstallerPackageName(packageName)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun validateApkFile(file: File) {
        if (!file.exists() || file.length() == 0L) {
            throw IllegalStateException(getString(R.string.err_empty_file, file.name))
        }
        val header = ByteArray(4)
        val read = file.inputStream().use { it.read(header) }
        val isZipHeader = read == 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
        if (!isZipHeader) {
            throw IllegalStateException(getString(R.string.err_invalid_apk, file.name))
        }
    }

    private fun extractArchiveContents(
        uri: Uri,
        tempDir: File,
        fileName: String,
        sourceSize: Long,
        onProgress: (String, Float?) -> Unit
    ): Pair<List<File>, List<File>> {
        val archiveFile = File(tempDir, "source_archive.zip")
        var lastDisplayedPct = -1

        onProgress(
            if (sourceSize > 0L) getString(R.string.prog_extracting_pct, fileName, 0)
            else getString(R.string.prog_extracting, fileName),
            if (sourceSize > 0L) 0f else null
        )

        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(archiveFile).use { output ->
                val buffer = ByteArray(32 * 1024)
                var copied = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    copied += read
                    if (sourceSize > 0L) {
                        val pct = ((copied * 35) / sourceSize).toInt().coerceIn(0, 35)
                        if (pct != lastDisplayedPct) {
                            lastDisplayedPct = pct
                            onProgress(
                                getString(R.string.prog_extracting_pct, fileName, pct),
                                pct / 100f
                            )
                        }
                    }
                }
                output.flush()
            }
        } ?: throw IllegalStateException(getString(R.string.err_open_archive))

        if (archiveFile.length() == 0L) {
            throw IllegalStateException(getString(R.string.err_empty_source))
        }

        val apkDir = File(tempDir, "apks").apply { mkdirs() }
        val obbDir = File(tempDir, "obbs").apply { mkdirs() }
        val allApks = mutableListOf<File>()
        val allObbs = mutableListOf<File>()

        try {
            ZipFile(archiveFile).use { zipFile ->
                var totalExtractBytes = 0L
                val countEntries = zipFile.entries()
                while (countEntries.hasMoreElements()) {
                    val entry = countEntries.nextElement()
                    val safeName = File(entry.name).name
                    if (entry.isDirectory || safeName.startsWith("._")) continue
                    val lower = safeName.lowercase()
                    if (lower.endsWith(".apk") || lower.endsWith(".obb")) {
                        if (entry.size > 0L) {
                            totalExtractBytes += entry.size
                        }
                    }
                }

                var extractedBytes = 0L
                val buffer = ByteArray(32 * 1024)
                val entries = zipFile.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val safeName = File(entry.name).name
                    if (entry.isDirectory || safeName.startsWith("._")) continue

                    when {
                        safeName.lowercase().endsWith(".apk") -> {
                            val outFile = File(apkDir, safeName)
                            zipFile.getInputStream(entry).use { input ->
                                FileOutputStream(outFile).use { output ->
                                    while (true) {
                                        val read = input.read(buffer)
                                        if (read == -1) break
                                        output.write(buffer, 0, read)
                                        extractedBytes += read
                                        if (totalExtractBytes > 0L) {
                                            val pct = (35 + ((extractedBytes * 60) / totalExtractBytes)).toInt().coerceIn(35, 95)
                                            if (pct != lastDisplayedPct) {
                                                lastDisplayedPct = pct
                                                onProgress(
                                                    getString(R.string.prog_extracting_pct, fileName, pct),
                                                    pct / 100f
                                                )
                                            }
                                        }
                                    }
                                    output.flush()
                                }
                            }
                            validateApkFile(outFile)
                            allApks.add(outFile)
                        }
                        safeName.lowercase().endsWith(".obb") -> {
                            val outFile = File(obbDir, safeName)
                            zipFile.getInputStream(entry).use { input ->
                                FileOutputStream(outFile).use { output ->
                                    while (true) {
                                        val read = input.read(buffer)
                                        if (read == -1) break
                                        output.write(buffer, 0, read)
                                        extractedBytes += read
                                        if (totalExtractBytes > 0L) {
                                            val pct = (35 + ((extractedBytes * 60) / totalExtractBytes)).toInt().coerceIn(35, 95)
                                            if (pct != lastDisplayedPct) {
                                                lastDisplayedPct = pct
                                                onProgress(
                                                    getString(R.string.prog_extracting_pct, fileName, pct),
                                                    pct / 100f
                                                )
                                            }
                                        }
                                    }
                                    output.flush()
                                }
                            }
                            if (outFile.length() > 0L) {
                                allObbs.add(outFile)
                            }
                        }
                    }
                }
            }
        } finally {
            archiveFile.delete()
        }

        return Pair(allApks, allObbs)
    }

    private fun getFileName(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        } catch (_: Throwable) {}
        return uri.lastPathSegment?.substringAfterLast('/') ?: "package.apk"
    }

    private fun getFileSize(uri: Uri): Long {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst() && idx >= 0 && !cursor.isNull(idx)) {
                    val size = cursor.getLong(idx)
                    if (size > 0L) return size
                }
            }
        } catch (_: Throwable) {}
        return -1L
    }
}

private fun isNewerVersion(remote: String, current: String): Boolean {
    val remoteParts = remote.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val currentParts = current.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val maxLen = maxOf(remoteParts.size, currentParts.size)
    for (i in 0 until maxLen) {
        val r = remoteParts.getOrElse(i) { 0 }
        val c = currentParts.getOrElse(i) { 0 }
        if (r > c) return true
        if (r < c) return false
    }
    return false
}

private fun getSavedLocaleTag(context: Context): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val sysLocales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
        if (sysLocales != null && !sysLocales.isEmpty) {
            return sysLocales.toLanguageTags().substringBefore(',')
        }
    }
    return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_APP_LOCALE, "")
        .orEmpty()
}

private fun applyAppLanguage(activity: Activity, languageTag: String) {
    activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_APP_LOCALE, languageTag)
        .apply()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val localeManager = activity.getSystemService(LocaleManager::class.java)
        localeManager?.applicationLocales = if (languageTag.isBlank()) {
            LocaleList.getEmptyLocaleList()
        } else {
            LocaleList.forLanguageTags(languageTag)
        }
    }
    activity.recreate()
}

private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap {
    val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: 128
    val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: 128
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap.asImageBitmap()
}

private fun loadHistory(context: Context): List<HistoryEntry> {
    val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_HISTORY, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        List(arr.length()) { idx ->
            val obj = arr.getJSONObject(idx)
            HistoryEntry(
                packageName = obj.getString("packageName"),
                appName = obj.getString("appName"),
                versionName = obj.getString("versionName"),
                timestamp = obj.getLong("timestamp"),
                installer = obj.optString("installer").takeIf { it.isNotBlank() }
            )
        }
    }.getOrDefault(emptyList())
}

private fun saveHistory(context: Context, entries: List<HistoryEntry>) {
    val arr = JSONArray()
    entries.take(15).forEach { item ->
        arr.put(
            JSONObject().apply {
                put("packageName", item.packageName)
                put("appName", item.appName)
                put("versionName", item.versionName)
                put("timestamp", item.timestamp)
                put("installer", item.installer ?: "")
            }
        )
    }
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_HISTORY, arr.toString())
        .apply()
}

@Composable
fun MaterialYouTheme(
    amoledBlack: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val darkTheme = isSystemInDarkTheme()
    val baseScheme = if (darkTheme) {
        dynamicDarkColorScheme(context)
    } else {
        dynamicLightColorScheme(context)
    }
    val colorScheme = if (darkTheme && amoledBlack) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0A0A0A),
            surfaceContainer = Color(0xFF121212),
            surfaceContainerHigh = Color(0xFF1A1A1A),
            surfaceContainerHighest = Color(0xFF222222)
        )
    } else {
        baseScheme
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayMaskScreen(
    shizukuRunning: Boolean,
    shizukuReady: Boolean,
    incomingFile: IncomingFile?,
    startupError: String?,
    prefs: AppPreferences,
    currentLocaleTag: String,
    onSelectLanguage: (String) -> Unit,
    onUpdatePrefs: (AppPreferences) -> Unit,
    onConsumeIncomingFile: () -> Unit,
    onRequestShizuku: () -> Unit,
    onPreparePackage: suspend (Uri, (String, Float?) -> Unit) -> Result<StagedPackage>,
    onCommitStaged: suspend (StagedPackage, AppPreferences, Set<String>?, (String, Float?) -> Unit) -> Result<InstallOutcome>,
    onCheckOta: suspend () -> Result<OtaReleaseInfo?>,
    onDownloadAndInstallOta: suspend (OtaReleaseInfo, (String, Float?) -> Unit) -> Result<Unit>,
    onLaunchApp: (String) -> Unit,
    onUninstallApp: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val idleStatus = stringResource(R.string.status_idle)
    val completedStatus = stringResource(R.string.status_completed)

    var isInstalling by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf(idleStatus) }
    var progressValue by remember { mutableStateOf<Float?>(null) }
    var completedOutcome by remember { mutableStateOf<InstallOutcome?>(null) }
    var stagedPreview by remember { mutableStateOf<StagedPackage?>(null) }
    var showCreditsDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var availableOtaRelease by remember { mutableStateOf<OtaReleaseInfo?>(null) }
    var isUpdatingOta by remember { mutableStateOf(false) }
    var otaProgressText by remember { mutableStateOf("") }
    var otaProgressValue by remember { mutableStateOf<Float?>(null) }
    var lastAttemptedUri by remember { mutableStateOf<Uri?>(null) }
    var lastInstallFailed by remember { mutableStateOf(false) }
    var historyList by remember { mutableStateOf(loadHistory(context)) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(startupError) {
        if (!startupError.isNullOrBlank()) {
            statusText = startupError
        }
    }

    LaunchedEffect(Unit) {
        if (prefs.autoCheckOta) {
            onCheckOta().onSuccess { release ->
                if (release != null) {
                    availableOtaRelease = release
                }
            }
        }
    }

    fun executeCommit(
        staged: StagedPackage,
        overridePrefs: AppPreferences = prefs,
        selectedIds: Set<String>? = null
    ) {
        isInstalling = true
        lastInstallFailed = false
        progressValue = null
        scope.launch {
            val res = onCommitStaged(staged, overridePrefs, selectedIds) { msg, prog ->
                statusText = msg
                progressValue = prog
            }
            isInstalling = false
            res.onSuccess { outcome ->
                lastInstallFailed = false
                statusText = completedStatus
                completedOutcome = outcome

                if (!outcome.packageName.isNullOrBlank()) {
                    val newEntry = HistoryEntry(
                        packageName = outcome.packageName,
                        appName = outcome.appLabel,
                        versionName = outcome.versionName,
                        timestamp = System.currentTimeMillis(),
                        installer = outcome.verifiedInstaller
                    )
                    val updated = listOf(newEntry) + historyList.filterNot { it.packageName == outcome.packageName }
                    historyList = updated.take(15)
                    saveHistory(context, historyList)
                }
            }.onFailure { err ->
                lastInstallFailed = true
                statusText = context.getString(R.string.status_error, err.message ?: "")
            }
        }
    }

    fun startFlow(uri: Uri, skipPreview: Boolean) {
        if (isInstalling) return
        isInstalling = true
        lastAttemptedUri = uri
        lastInstallFailed = false
        progressValue = null
        scope.launch {
            val prepRes = onPreparePackage(uri) { msg, prog ->
                statusText = msg
                progressValue = prog
            }
            prepRes.onSuccess { staged ->
                if (skipPreview) {
                    executeCommit(staged, prefs, selectedIds = null)
                } else {
                    isInstalling = false
                    progressValue = null
                    statusText = idleStatus
                    stagedPreview = staged
                }
            }.onFailure { err ->
                isInstalling = false
                progressValue = null
                lastInstallFailed = true
                statusText = context.getString(R.string.status_error, err.message ?: "")
            }
        }
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) startFlow(uri, skipPreview = false)
    }

    LaunchedEffect(shizukuReady, incomingFile) {
        if (incomingFile != null && !shizukuReady) {
            statusText = context.getString(R.string.status_file_ready, incomingFile.name)
            return@LaunchedEffect
        }
        if (!shizukuReady || isInstalling) return@LaunchedEffect

        if (incomingFile != null) {
            val uriToInstall = incomingFile.uri
            onConsumeIncomingFile()
            startFlow(uriToInstall, skipPreview = prefs.autoInstallOnOpenWith)
        }
    }

    Scaffold(
        topBar = {
            LargeTopAppBar(
                navigationIcon = {
                    IconButton(onClick = { showLanguageDialog = true }) {
                        Icon(
                            imageVector = AppIcons.Language,
                            contentDescription = stringResource(R.string.change_language)
                        )
                    }
                },
                title = {
                    Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold)
                },
                actions = {
                    IconButton(onClick = { showCreditsDialog = true }) {
                        Icon(
                            imageVector = AppIcons.Info,
                            contentDescription = stringResource(R.string.info_content_desc)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ElevatedCard(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = if (shizukuReady)
                        MaterialTheme.colorScheme.secondaryContainer
                    else
                        MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = if (shizukuReady) AppIcons.Verified else AppIcons.Warning,
                        contentDescription = null,
                        tint = if (shizukuReady)
                            MaterialTheme.colorScheme.onSecondaryContainer
                        else
                            MaterialTheme.colorScheme.onErrorContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                shizukuReady -> stringResource(R.string.shizuku_active)
                                shizukuRunning -> stringResource(R.string.shizuku_permission_required)
                                else -> stringResource(R.string.shizuku_not_running)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = when {
                                shizukuReady -> stringResource(R.string.spoofing_active)
                                shizukuRunning -> stringResource(R.string.tap_to_grant)
                                else -> stringResource(R.string.start_shizuku_hint)
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (!shizukuReady && shizukuRunning) {
                        FilledTonalButton(onClick = onRequestShizuku) {
                            Text(stringResource(R.string.authorize))
                        }
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = AppIcons.InstallMobile,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyLarge
                    )
                    AnimatedVisibility(visible = isInstalling) {
                        if (progressValue == null) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(
                                progress = { progressValue ?: 0f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    Button(
                        onClick = { pickerLauncher.launch(arrayOf("*/*")) },
                        enabled = shizukuReady && !isInstalling,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                    ) {
                        Icon(AppIcons.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.select_file_btn))
                    }
                    if (lastInstallFailed && lastAttemptedUri != null && !isInstalling) {
                        OutlinedButton(
                            onClick = { lastAttemptedUri?.let { startFlow(it, skipPreview = false) } },
                            enabled = shizukuReady,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Icon(AppIcons.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.retry_same_file_btn))
                        }
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.install_options_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    FlagSwitchRow(
                        title = stringResource(R.string.flag_downgrade_title),
                        subtitle = stringResource(R.string.flag_downgrade_sub),
                        checked = prefs.allowDowngrade,
                        enabled = !isInstalling,
                        onCheckedChange = { onUpdatePrefs(prefs.copy(allowDowngrade = it)) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    FlagSwitchRow(
                        title = stringResource(R.string.flag_low_sdk_title),
                        subtitle = stringResource(R.string.flag_low_sdk_sub),
                        checked = prefs.bypassLowTargetSdk,
                        enabled = !isInstalling,
                        onCheckedChange = { onUpdatePrefs(prefs.copy(bypassLowTargetSdk = it)) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    FlagSwitchRow(
                        title = stringResource(R.string.flag_grant_perms_title),
                        subtitle = stringResource(R.string.flag_grant_perms_sub),
                        checked = prefs.grantAllPermissions,
                        enabled = !isInstalling,
                        onCheckedChange = { onUpdatePrefs(prefs.copy(grantAllPermissions = it)) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    FlagSwitchRow(
                        title = stringResource(R.string.opt_auto_open_with_title),
                        subtitle = stringResource(R.string.opt_auto_open_with_sub),
                        checked = prefs.autoInstallOnOpenWith,
                        enabled = !isInstalling,
                        onCheckedChange = { onUpdatePrefs(prefs.copy(autoInstallOnOpenWith = it)) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    FlagSwitchRow(
                        title = stringResource(R.string.opt_amoled_title),
                        subtitle = stringResource(R.string.opt_amoled_sub),
                        checked = prefs.amoledBlack,
                        enabled = true,
                        onCheckedChange = { onUpdatePrefs(prefs.copy(amoledBlack = it)) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    FlagSwitchRow(
                        title = stringResource(R.string.opt_auto_ota_title),
                        subtitle = stringResource(R.string.opt_auto_ota_sub),
                        checked = prefs.autoCheckOta,
                        enabled = true,
                        onCheckedChange = { onUpdatePrefs(prefs.copy(autoCheckOta = it)) }
                    )
                }
            }

            if (historyList.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.history_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            TextButton(
                                onClick = {
                                    historyList = emptyList()
                                    saveHistory(context, emptyList())
                                }
                            ) {
                                Text(stringResource(R.string.history_clear))
                            }
                        }

                        historyList.forEachIndexed { index, entry ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            }
                            HistoryItemRow(
                                entry = entry,
                                onOpen = { onLaunchApp(entry.packageName) },
                                onUninstall = { onUninstallApp(entry.packageName) }
                            )
                        }
                    }
                }
            }
        }
    }

    stagedPreview?.let { staged ->
        PackagePreviewBottomSheet(
            staged = staged,
            allowDowngrade = prefs.allowDowngrade,
            onToggleDowngrade = { enabled ->
                onUpdatePrefs(prefs.copy(allowDowngrade = enabled))
            },
            onDismiss = {
                staged.stagingDir.deleteRecursively()
                stagedPreview = null
            },
            onConfirmInstall = { enableDowngradeNow, selectedIds ->
                val effectivePrefs = if (enableDowngradeNow && !prefs.allowDowngrade) {
                    val updated = prefs.copy(allowDowngrade = true)
                    onUpdatePrefs(updated)
                    updated
                } else {
                    prefs
                }
                stagedPreview = null
                executeCommit(staged, effectivePrefs, selectedIds)
            }
        )
    }

    if (showLanguageDialog) {
        LanguagePickerDialog(
            currentTag = currentLocaleTag,
            onDismiss = { showLanguageDialog = false },
            onSelect = { tag ->
                showLanguageDialog = false
                onSelectLanguage(tag)
            }
        )
    }

    if (showCreditsDialog) {
        CreditsDialog(
            onCheckOta = onCheckOta,
            onUpdateFound = { release ->
                showCreditsDialog = false
                availableOtaRelease = release
            },
            onDismiss = { showCreditsDialog = false }
        )
    }

    availableOtaRelease?.let { release ->
        OtaUpdateDialog(
            release = release,
            shizukuReady = shizukuReady,
            isUpdating = isUpdatingOta,
            progressText = otaProgressText,
            progressValue = otaProgressValue,
            onDismiss = {
                if (!isUpdatingOta) availableOtaRelease = null
            },
            onStartUpdate = {
                if (isUpdatingOta) return@OtaUpdateDialog
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                isUpdatingOta = true
                otaProgressValue = null
                scope.launch {
                    val res = onDownloadAndInstallOta(release) { msg, prog ->
                        otaProgressText = msg
                        otaProgressValue = prog
                    }
                    isUpdatingOta = false
                    res.onSuccess {
                        availableOtaRelease = null
                    }.onFailure { err ->
                        otaProgressText = context.getString(R.string.status_error, err.message ?: "")
                    }
                }
            }
        )
    }

    completedOutcome?.let { outcome ->
        val pkg = outcome.packageName.orEmpty()
        val installer = outcome.verifiedInstaller
        val isPlayStore = installer == "com.android.vending"

        AlertDialog(
            onDismissRequest = { completedOutcome = null },
            icon = { Icon(AppIcons.CheckCircle, contentDescription = null) },
            title = { Text(stringResource(R.string.dialog_done_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (pkg.isNotBlank()) stringResource(R.string.dialog_done_msg_pkg, pkg)
                        else stringResource(R.string.dialog_done_msg_generic)
                    )
                    if (!installer.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isPlayStore)
                                MaterialTheme.colorScheme.secondaryContainer
                            else
                                MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPlayStore) AppIcons.Verified else AppIcons.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = if (isPlayStore)
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    else
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = if (isPlayStore)
                                        stringResource(R.string.verified_source_badge, installer)
                                    else
                                        stringResource(R.string.unverified_source_badge, installer),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (pkg.isNotBlank()) {
                    Button(onClick = {
                        completedOutcome = null
                        onLaunchApp(pkg)
                    }) {
                        Text(stringResource(R.string.open_app))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { completedOutcome = null }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }
}

@Composable
fun LanguagePickerDialog(
    currentTag: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val systemDefaultText = stringResource(R.string.system_default_language)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(AppIcons.Language, contentDescription = null) },
        title = { Text(stringResource(R.string.change_language)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SUPPORTED_LANGUAGES.forEach { option ->
                    val isSelected = if (option.tag.isEmpty()) {
                        currentTag.isEmpty()
                    } else {
                        currentTag.equals(option.tag, ignoreCase = true) ||
                                currentTag.startsWith(option.tag.substringBefore('-'), ignoreCase = true)
                    }
                    val label = if (option.tag.isEmpty()) systemDefaultText else option.nativeLabel

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelect(option.tag) }
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        }
    )
}

@Composable
fun OtaUpdateDialog(
    release: OtaReleaseInfo,
    shizukuReady: Boolean,
    isUpdating: Boolean,
    progressText: String,
    progressValue: Float?,
    onDismiss: () -> Unit,
    onStartUpdate: () -> Unit
) {
    val context = LocalContext.current
    val currentVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }
    val canDirectInstall = shizukuReady && !release.apkDownloadUrl.isNullOrBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(AppIcons.SystemUpdate, contentDescription = null) },
        title = { Text(stringResource(R.string.ota_available_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = stringResource(R.string.ota_version_diff, currentVersion, release.versionName),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                Text(
                    text = release.changelog.ifBlank { stringResource(R.string.ota_no_changelog) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (isUpdating || progressText.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = progressText,
                            style = MaterialTheme.typography.labelMedium
                        )
                        if (isUpdating) {
                            if (progressValue == null) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(
                                    progress = { progressValue },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onStartUpdate,
                enabled = !isUpdating
            ) {
                Text(
                    text = if (canDirectInstall)
                        stringResource(R.string.ota_update_now)
                    else
                        stringResource(R.string.ota_open_github)
                )
            }
        },
        dismissButton = {
            if (!isUpdating) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.ota_later))
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PackagePreviewBottomSheet(
    staged: StagedPackage,
    allowDowngrade: Boolean,
    onToggleDowngrade: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onConfirmInstall: (Boolean, Set<String>) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedIds by remember(staged) {
        mutableStateOf(
            staged.components
                .filter { it.defaultSelected || it.required }
                .map { it.id }
                .toSet()
        )
    }

    val selectedComponents = remember(staged, selectedIds) {
        staged.components.filter { it.required || it.id in selectedIds }
    }
    val selectedTotalBytes = remember(selectedComponents) {
        selectedComponents.sumOf { it.sizeBytes }
    }
    val selectedApkCount = remember(selectedComponents) {
        selectedComponents.count { it.type != BundleComponentType.OBB }
    }
    val selectedObbCount = remember(selectedComponents) {
        selectedComponents.count { it.type == BundleComponentType.OBB }
    }
    val formattedSize = remember(selectedTotalBytes) {
        Formatter.formatShortFileSize(context, selectedTotalBytes)
    }

    var autoEnableDowngrade by remember(staged) {
        mutableStateOf(staged.relation == InstallRelation.DOWNGRADE && !allowDowngrade)
    }

    fun toggleComponent(comp: BundleComponent) {
        if (comp.required) return
        selectedIds = if (comp.id in selectedIds) {
            selectedIds - comp.id
        } else {
            selectedIds + comp.id
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (staged.appIcon != null) {
                    Image(
                        bitmap = staged.appIcon,
                        contentDescription = null,
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(16.dp))
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(64.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AppIcons.Android,
                                contentDescription = null,
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = staged.appLabel,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = staged.packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.preview_details, formattedSize, selectedApkCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            val badgeColors = when (staged.relation) {
                InstallRelation.NEW_INSTALL -> Pair(
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.onPrimaryContainer
                )
                InstallRelation.UPDATE -> Pair(
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer
                )
                InstallRelation.DOWNGRADE -> Pair(
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer
                )
                InstallRelation.REINSTALL -> Pair(
                    MaterialTheme.colorScheme.surfaceVariant,
                    MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = badgeColors.first,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = when (staged.relation) {
                            InstallRelation.NEW_INSTALL -> stringResource(R.string.preview_new_install)
                            InstallRelation.UPDATE -> stringResource(R.string.preview_update)
                            InstallRelation.DOWNGRADE -> stringResource(R.string.preview_downgrade)
                            InstallRelation.REINSTALL -> stringResource(R.string.preview_reinstall)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = badgeColors.second
                    )
                    Text(
                        text = if (staged.installedVersionName != null) {
                            stringResource(
                                R.string.preview_version_change,
                                staged.installedVersionName,
                                staged.versionName
                            )
                        } else {
                            "v${staged.versionName} (${staged.versionCode})"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = badgeColors.second
                    )
                }
            }

            if (selectedObbCount > 0) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.FolderZip,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = stringResource(R.string.preview_obb_included, selectedObbCount),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            if (staged.components.size > 1) {
                val baseAndArchItems = remember(staged) {
                    staged.components.filter {
                        it.type == BundleComponentType.BASE || it.type == BundleComponentType.ARCHITECTURE
                    }
                }
                val languageItems = remember(staged) {
                    staged.components.filter { it.type == BundleComponentType.LANGUAGE }
                }
                val obbItems = remember(staged) {
                    staged.components.filter { it.type == BundleComponentType.OBB }
                }
                val extraItems = remember(staged) {
                    staged.components.filter {
                        it.type == BundleComponentType.DENSITY || it.type == BundleComponentType.FEATURE
                    }
                }

                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.bundle_contents_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(
                                        R.string.bundle_selected_summary,
                                        selectedComponents.size,
                                        staged.components.size
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = {
                                        selectedIds = staged.components
                                            .filter { it.defaultSelected || it.required }
                                            .map { it.id }
                                            .toSet()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.bundle_select_recommended),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        selectedIds = staged.components.map { it.id }.toSet()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.bundle_select_all),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        Text(
                            text = stringResource(R.string.bundle_base_arch_group),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        baseAndArchItems.forEach { item ->
                            BundleComponentRow(
                                item = item,
                                checked = true,
                                onToggle = {}
                            )
                        }

                        if (languageItems.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            val selLangCount = languageItems.count { it.id in selectedIds }
                            Text(
                                text = "${stringResource(R.string.bundle_languages_group)} ($selLangCount/${languageItems.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            languageItems.forEach { item ->
                                BundleComponentRow(
                                    item = item,
                                    checked = item.id in selectedIds,
                                    onToggle = { toggleComponent(item) }
                                )
                            }
                        }

                        if (obbItems.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            val selObbCount = obbItems.count { it.id in selectedIds }
                            Text(
                                text = "${stringResource(R.string.bundle_obb_group)} ($selObbCount/${obbItems.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            obbItems.forEach { item ->
                                BundleComponentRow(
                                    item = item,
                                    checked = item.id in selectedIds,
                                    onToggle = { toggleComponent(item) }
                                )
                            }
                        }

                        if (extraItems.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            val selExtraCount = extraItems.count { it.id in selectedIds }
                            Text(
                                text = "${stringResource(R.string.bundle_other_splits_group)} ($selExtraCount/${extraItems.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            extraItems.forEach { item ->
                                BundleComponentRow(
                                    item = item,
                                    checked = item.id in selectedIds,
                                    onToggle = { toggleComponent(item) }
                                )
                            }
                        }
                    }
                }
            }

            if (staged.relation == InstallRelation.DOWNGRADE && !allowDowngrade) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = autoEnableDowngrade,
                            role = Role.Checkbox,
                            onValueChange = {
                                autoEnableDowngrade = it
                                onToggleDowngrade(it)
                            }
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Checkbox(checked = autoEnableDowngrade, onCheckedChange = null)
                    Text(
                        text = stringResource(R.string.preview_enable_downgrade_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                ) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = { onConfirmInstall(autoEnableDowngrade, selectedIds) },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                ) {
                    Icon(AppIcons.DownloadDone, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.install_btn))
                }
            }
        }
    }
}

@Composable
fun BundleComponentRow(
    item: BundleComponent,
    checked: Boolean,
    onToggle: () -> Unit
) {
    val context = LocalContext.current
    val sizeText = remember(item.sizeBytes) {
        Formatter.formatShortFileSize(context, item.sizeBytes)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = !item.required, onClick = onToggle)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = !item.required
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${item.subLabel} • $sizeText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (item.required) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = stringResource(R.string.bundle_required_tag),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
fun HistoryItemRow(
    entry: HistoryEntry,
    onOpen: () -> Unit,
    onUninstall: () -> Unit
) {
    val context = LocalContext.current
    val appIcon = remember(entry.packageName) {
        runCatching {
            drawableToImageBitmap(context.packageManager.getApplicationIcon(entry.packageName))
        }.getOrNull()
    }
    val formattedDate = remember(entry.timestamp) {
        SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()).format(Date(entry.timestamp))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (appIcon != null) {
            Image(
                bitmap = appIcon,
                contentDescription = null,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
        } else {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = AppIcons.Android,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.appName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "v${entry.versionName} • $formattedDate",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        IconButton(onClick = onOpen, enabled = appIcon != null) {
            Icon(
                imageVector = AppIcons.OpenInNew,
                contentDescription = stringResource(R.string.open_app)
            )
        }
        IconButton(onClick = onUninstall, enabled = appIcon != null) {
            Icon(
                imageVector = AppIcons.DeleteOutline,
                contentDescription = stringResource(R.string.history_uninstall)
            )
        }
    }
}

@Composable
fun CreditsDialog(
    onCheckOta: suspend () -> Result<OtaReleaseInfo?>,
    onUpdateFound: (OtaReleaseInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }
    var isCheckingOta by remember { mutableStateOf(false) }
    var otaStatusMessage by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = null,
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AndroidView(
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            setImageDrawable(ctx.packageManager.getApplicationIcon(ctx.packageName))
                        }
                    },
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                )
                Text(
                    text = "${stringResource(R.string.app_name)} v$versionName",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = stringResource(R.string.credits_created_by),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }
                Text(
                    text = stringResource(R.string.credits_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = {
                        if (isCheckingOta) return@OutlinedButton
                        isCheckingOta = true
                        otaStatusMessage = context.getString(R.string.ota_checking)
                        scope.launch {
                            val res = onCheckOta()
                            isCheckingOta = false
                            res.onSuccess { release ->
                                if (release != null) {
                                    onUpdateFound(release)
                                } else {
                                    otaStatusMessage = context.getString(R.string.ota_up_to_date, versionName)
                                }
                            }.onFailure { err ->
                                otaStatusMessage = context.getString(R.string.ota_check_failed, err.message ?: "")
                            }
                        }
                    },
                    enabled = !isCheckingOta,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = AppIcons.SystemUpdate,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ota_check_btn))
                }

                otaStatusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                ) {
                    FilledTonalButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_URL)))
                            }
                        },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = GitHubIcon,
                            contentDescription = stringResource(R.string.github),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.github))
                    }
                    FilledTonalButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(INSTAGRAM_URL)))
                            }
                        },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = InstagramIcon,
                            contentDescription = stringResource(R.string.instagram),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.instagram))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        }
    )
}

private object AppIcons {
    val Language: ImageVector by lazy {
        buildVector(
            "Language",
            "M11.99,2C6.47,2 2,6.48 2,12s4.47,10 9.99,10C17.52,22 22,17.52 22,12S17.52,2 11.99,2zM18.92,8h-2.95c-0.32,-1.25 -0.78,-2.45 -1.38,-3.56 1.84,0.63 3.37,1.91 4.33,3.56zM12,4.04c0.83,1.2 1.48,2.53 1.91,3.96h-3.82c0.43,-1.43 1.08,-2.76 1.91,-3.96zM4.26,14C4.1,13.36 4,12.69 4,12s0.1,-1.36 0.26,-2h3.38c-0.08,0.66 -0.14,1.32 -0.14,2 0,0.68 0.06,1.34 0.14,2L4.26,14zM5.08,16h2.95c0.32,1.25 0.78,2.45 1.38,3.56 -1.84,-0.63 -3.37,-1.9 -4.33,-3.56zM8.03,8L5.08,8c0.96,-1.66 2.49,-2.93 4.33,-3.56C8.81,5.55 8.35,6.75 8.03,8zM12,19.96c-0.83,-1.2 -1.48,-2.53 -1.91,-3.96h3.82c-0.43,1.43 -1.08,2.76 -1.91,3.96zM14.34,14L9.66,14c-0.09,-0.66 -0.16,-1.32 -0.16,-2 0,-0.68 0.07,-1.35 0.16,-2h4.68c0.09,0.65 0.16,1.32 0.16,2 0,0.68 -0.07,1.34 -0.16,2zM14.59,19.56c0.6,-1.11 1.06,-2.31 1.38,-3.56h2.95c-0.96,1.65 -2.49,2.93 -4.33,3.56zM16.36,14c0.08,-0.66 0.14,-1.32 0.14,-2 0,-0.68 -0.06,-1.34 -0.14,-2h3.38c0.16,0.64 0.26,1.31 0.26,2s-0.1,1.36 -0.26,2h-3.38z"
        )
    }
    val SystemUpdate: ImageVector by lazy {
        buildVector(
            "SystemUpdate",
            "M17,1.01L7,1c-1.1,0 -2,0.9 -2,2v18c0,1.1 0.9,2 2,2h10c1.1,0 2,-0.9 2,-2V3c0,-1.1 -0.9,-1.99 -2,-1.99zM17,19H7V5h10v14zM16,13h-3V8h-2v5H8l4,4 4,-4z"
        )
    }
    val Info: ImageVector by lazy {
        buildVector(
            "Info",
            "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM13,17h-2v-6h2v6zM13,9h-2L11,7h2v2z"
        )
    }
    val Verified: ImageVector by lazy {
        buildVector(
            "Verified",
            "M12,1L3,5v6c0,5.55 3.84,10.74 9,12 5.16,-1.26 9,-6.45 9,-12L21,5l-9,-4zM10,17l-4,-4 1.41,-1.41L10,14.17l6.59,-6.59L18,9l-8,8z"
        )
    }
    val Warning: ImageVector by lazy {
        buildVector(
            "Warning",
            "M1,21h22L12,2 1,21zM13,18h-2v-2h2v2zM13,14h-2v-4h2v4z"
        )
    }
    val InstallMobile: ImageVector by lazy {
        buildVector(
            "InstallMobile",
            "M17,18H7V6h7V1H7C5.9,1 5,1.9 5,3v18c0,1.1 0.9,2 2,2h10c1.1,0 2,-0.9 2,-2v-5h-2V18zM18,14l5,-5 -1.41,-1.41L19,10.17V3h-2v7.17l-2.59,-2.58L13,9L18,14z"
        )
    }
    val FolderOpen: ImageVector by lazy {
        buildVector(
            "FolderOpen",
            "M20,6h-8l-2,-2H4C2.9,4 2.01,4.9 2.01,6L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8C22,6.9 21.1,6 20,6zM20,18H4V8h16V18z"
        )
    }
    val Refresh: ImageVector by lazy {
        buildVector(
            "Refresh",
            "M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4L17.65,6.35z"
        )
    }
    val CheckCircle: ImageVector by lazy {
        buildVector(
            "CheckCircle",
            "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM10,17l-5,-5 1.41,-1.41L10,14.17l7.59,-7.59L19,8l-9,9z"
        )
    }
    val Android: ImageVector by lazy {
        buildVector(
            "Android",
            "M17.6,9.48l1.84,-3.18c0.16,-0.31 0.04,-0.69 -0.26,-0.85 -0.29,-0.15 -0.65,-0.06 -0.83,0.22l-1.88,3.24c-2.86,-1.21 -6.08,-1.21 -8.94,0L5.65,5.67c-0.19,-0.28 -0.54,-0.37 -0.83,-0.22 -0.3,0.16 -0.42,0.54 -0.26,0.85l1.84,3.18C4.8,10.85 3.5,12.62 3.5,14.5h17C20.5,12.62 19.2,10.85 17.6,9.48zM8.5,12.75c-0.41,0 -0.75,-0.34 -0.75,-0.75s0.34,-0.75 0.75,-0.75 0.75,0.34 0.75,0.75S8.91,12.75 8.5,12.75zM15.5,12.75c-0.41,0 -0.75,-0.34 -0.75,-0.75s0.34,-0.75 0.75,-0.75 0.75,0.34 0.75,0.75S15.91,12.75 15.5,12.75z"
        )
    }
    val FolderZip: ImageVector by lazy {
        buildVector(
            "FolderZip",
            "M20,6h-8l-2,-2H4C2.9,4 2.01,4.9 2.01,6L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8C22,6.9 21.1,6 20,6zM18,12h-2v2h2v2h-2v2h-2v-2h2v-2h-2v-2h2v-2h-2V8h2v2h2V12z"
        )
    }
    val DownloadDone: ImageVector by lazy {
        buildVector(
            "DownloadDone",
            "M5,18h14v2H5V18zM9.6,15.3L5,10.7l2,-1.9 2.6,2.6L17,4l2,2L9.6,15.3z"
        )
    }
    val OpenInNew: ImageVector by lazy {
        buildVector(
            "OpenInNew",
            "M19,19H5V5h7V3H5C3.89,3 3,3.9 3,5v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2v-7h-2V19zM14,3v2h3.59l-9.83,9.83 1.41,1.41L19,6.41V10h2V3H14z"
        )
    }
    val DeleteOutline: ImageVector by lazy {
        buildVector(
            "DeleteOutline",
            "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6V19zM8,9h8v10H8V9zM15.5,4l-1,-1h-5l-1,1H5v2h14V4H15.5z"
        )
    }

    private fun buildVector(name: String, pathData: String): ImageVector {
        val nodes = PathParser().parsePathString(pathData).toNodes()
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(
            pathData = nodes,
            fill = SolidColor(Color.Black)
        ).build()
    }
}

private val GitHubIcon: ImageVector by lazy {
    val nodes = PathParser().parsePathString(
        "M12,2C6.477,2 2,6.484 2,12.017c0,4.425 2.865,8.18 6.839,9.504 0.5,0.092 0.682,-0.217 0.682,-0.483 0,-0.237 -0.008,-0.868 -0.013,-1.703 -2.782,0.605 -3.369,-1.343 -3.369,-1.343 -0.454,-1.158 -1.11,-1.466 -1.11,-1.466 -0.908,-0.62 0.069,-0.608 0.069,-0.608 1.003,0.07 1.53,1.032 1.53,1.032 0.892,1.53 2.341,1.088 2.91,0.832 0.092,-0.647 0.35,-1.088 0.636,-1.338 -2.22,-0.253 -4.555,-1.113 -4.555,-4.951 0,-1.093 0.39,-1.988 1.029,-2.688 -0.103,-0.253 -0.446,-1.272 0.098,-2.65 0,0 0.84,-0.27 2.75,1.026A9.564,9.564 0,0 1,12 6.844c0.85,0.004 1.705,0.115 2.504,0.337 1.909,-1.296 2.747,-1.027 2.747,-1.027 0.546,1.379 0.202,2.398 0.1,2.651 0.64,0.7 1.028,1.595 1.028,2.688 0,3.848 -2.339,4.695 -4.566,4.943 0.359,0.309 0.678,0.92 0.678,1.855 0,1.338 -0.012,2.419 -0.012,2.747 0,0.268 0.18,0.58 0.688,0.482A10.019,10.019 0,0 0,22 12.017C22,6.484 17.522,2 12,2Z"
    ).toNodes()
    ImageVector.Builder(
        name = "GitHub",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).addPath(
        pathData = nodes,
        fill = SolidColor(Color.Black)
    ).build()
}

private val InstagramIcon: ImageVector by lazy {
    val nodes = PathParser().parsePathString(
        "M7.8,2h8.4C19.4,2 22,4.6 22,7.8v8.4a5.8,5.8 0,0 1,-5.8 5.8H7.8C4.6,22 2,19.4 2,16.2V7.8A5.8,5.8 0,0 1,7.8 2m-.2,2A3.6,3.6 0,0 0,4 7.6v8.8C4,18.39 5.61,20 7.6,20h8.8a3.6,3.6 0,0 0,3.6 -3.6V7.6C20,5.61 18.39,4 16.4,4H7.6m9.65,1.5a1.25,1.25 0,0 1,1.25 1.25A1.25,1.25 0,0 1,17.25 8 1.25,1.25 0,0 1,16 6.75a1.25,1.25 0,0 1,1.25 -1.25M12,7a5,5 0,0 1,5 5 5,5 0,0 1,-5 5 5,5 0,0 1,-5 -5 5,5 0,0 1,5 -5m0,2a3,3 0,0 0,-3 3 3,3 0,0 0,3 3 3,3 0,0 0,3 -3 3,3 0,0 0,-3 -3Z"
    ).toNodes()
    ImageVector.Builder(
        name = "Instagram",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).addPath(
        pathData = nodes,
        fill = SolidColor(Color.Black)
    ).build()
}

@Composable
fun FlagSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled
        )
    }
}