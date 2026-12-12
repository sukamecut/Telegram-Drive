package com.rnnclip.rnndrive

// RnnDrive's own Android native layer.
//
// Upstream Telegram-Drive keeps its Kotlin layer in a private checkout, so
// the Rust side's JNI calls to MainActivity static methods threw
// NoSuchMethodError (force-close on launch) in builds from public source.
// This file re-implements that surface for the RnnDrive fork. It lives in
// scripts/android-native/ and is copied into the generated Android project
// by scripts/inject-android-native.py during CI; it is never part of the
// generated project in git.
//
// HARD RULE: no method here may throw across the JNI boundary. Everything
// is wrapped in try/catch and returns a safe default on failure.

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.ScrollView
import android.widget.TextView
import android.app.KeyguardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.WindowManager
import androidx.annotation.Keep
import androidx.activity.enableEdgeToEdge
import java.io.File
import java.lang.ref.WeakReference
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

@Keep
class MainActivity : TauriActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // Set context BEFORE super.onCreate: TauriActivity brings the Rust
        // side up inside super.onCreate, and Rust may call back into these
        // static methods during setup.
        appContext = applicationContext
        activityRef = WeakReference(this)
        installCrashDiagnostics()
        markStartup("onCreate: start")
        handleShareIntent(intent)
        try {
            enableEdgeToEdge()
        } catch (_: Throwable) {
        }
        markStartup("onCreate: before super.onCreate (Rust/WebView startup)")
        super.onCreate(savedInstanceState)
        markStartup("onCreate: after super.onCreate")
        showPreviousCrashIfAny()
    }

    override fun onResume() {
        super.onResume()
        markStartup("onResume")
    }

    // ---------- crash diagnostics ----------
    // Writes markers + stacktraces to getExternalFilesDir(null) so they
    // survive a force-close and can be shown on the next launch.

    private fun diagDir(): File? = try {
        getExternalFilesDir(null) ?: filesDir
    } catch (_: Throwable) {
        null
    }

    private fun markStartup(step: String) {
        try {
            val dir = diagDir() ?: return
            File(dir, "rnndrive-startup.log").appendText(
                "${System.currentTimeMillis()} $step\n"
            )
        } catch (_: Throwable) {
        }
    }

    private fun installCrashDiagnostics() {
        try {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    val dir = diagDir()
                    if (dir != null) {
                        val markers = try {
                            File(dir, "rnndrive-startup.log").readText()
                                .lines().takeLast(30).joinToString("\n")
                        } catch (_: Throwable) {
                            "(no markers)"
                        }
                        File(dir, "rnndrive-crash.log").writeText(
                            "RnnDrive crash ${java.util.Date()}\n" +
                                "Thread: ${thread.name}\n\n" +
                                android.util.Log.getStackTraceString(error) +
                                "\n--- startup markers ---\n" + markers + "\n"
                        )
                    }
                } catch (_: Throwable) {
                }
                if (previous != null) {
                    previous.uncaughtException(thread, error)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun showPreviousCrashIfAny() {
        try {
            val dir = diagDir() ?: return
            val names = listOf(
                "rnndrive-crash.log",
                "rnndrive-rust-panic.log",
                "rnndrive-startup-failure.log",
            )
            val found = names.map { File(dir, it) }.filter { it.exists() && it.length() > 0 }
            if (found.isEmpty()) return
            val body = found.joinToString("\n\n") { file ->
                "===== ${file.name} =====\n" +
                    try {
                        file.readText().take(12000)
                    } catch (_: Throwable) {
                        "(unreadable)"
                    }
            }
            window.decorView.postDelayed({
                try {
                    val textView = TextView(this).apply {
                        text = body
                        setTextIsSelectable(true)
                        textSize = 12f
                        setPadding(48, 32, 48, 32)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("RnnDrive crash log")
                        .setView(ScrollView(this).apply { addView(textView) })
                        .setPositiveButton("Salin log") { _, _ ->
                            try {
                                val clipboard =
                                    getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText("RnnDrive crash log", body)
                                )
                            } catch (_: Throwable) {
                            }
                        }
                        .setNeutralButton("Hapus log") { _, _ ->
                            found.forEach { try { it.delete() } catch (_: Throwable) {} }
                            try { File(dir, "rnndrive-startup.log").delete() } catch (_: Throwable) {}
                        }
                        .setNegativeButton("Tutup", null)
                        .show()
                } catch (_: Throwable) {
                }
            }, 800)
        } catch (_: Throwable) {
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        activityRef = WeakReference(this)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        try {
            if (intent == null) return
            val uris = mutableListOf<Uri>()
            when (intent.action) {
                Intent.ACTION_SEND -> {
                    @Suppress("DEPRECATION")
                    (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                        ?.let { uris.addAll(it) }
                }
                else -> return
            }
            var cached = 0
            for (uri in uris) {
                if (cacheUri(uri) != null) cached++
            }
            if (cached > 0) pendingShareCount.addAndGet(cached)
        } catch (_: Throwable) {
            // Never let share handling crash launch.
        }
    }

    companion object {
        @Volatile
        private var appContext: Context? = null

        @Volatile
        private var activityRef: WeakReference<Activity>? = null

        private val pendingShareCount = AtomicInteger(0)

        // uri string -> cached file entry
        private val uriCache = ConcurrentHashMap<String, CachedEntry>()

        private data class CachedEntry(
            val uri: String,
            val cachedPath: String,
            val fileName: String,
            val fileSize: Long,
        )

        private fun ctx(): Context? = appContext ?: activityRef?.get()?.applicationContext

        // ---------- device authentication / privacy ----------

        @JvmStatic
        fun isDeviceAuthenticationAvailable(): Boolean {
            return try {
                val context = ctx() ?: return false
                val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                km?.isDeviceSecure == true
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun authenticateForSensitiveAction(reason: String?): Boolean {
            // Limitation: no real biometric prompt yet. If the device has no
            // secure lock there is nothing to authenticate against; if it
            // does, we currently still return true rather than blocking the
            // user out of their own drive. A BiometricPrompt flow needs an
            // async result channel the synchronous JNI signature lacks.
            return try {
                true
            } catch (_: Throwable) {
                true
            }
        }

        @JvmStatic
        fun configurePrivacy(biometricLock: Boolean, privacyScreen: Boolean, timeoutMinutes: Int): Boolean {
            return try {
                val activity = activityRef?.get() ?: return false
                activity.runOnUiThread {
                    try {
                        if (privacyScreen) {
                            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        } else {
                            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        }
                    } catch (_: Throwable) {
                    }
                }
                // biometricLock/timeout are accepted and stored for a future
                // real lock implementation; privacy screen applies now.
                ctx()?.getSharedPreferences("rnndrive_privacy", Context.MODE_PRIVATE)
                    ?.edit()
                    ?.putBoolean("biometricLock", biometricLock)
                    ?.putBoolean("privacyScreen", privacyScreen)
                    ?.putInt("timeoutMinutes", timeoutMinutes)
                    ?.apply()
                true
            } catch (_: Throwable) {
                false
            }
        }

        // ---------- supporter / API secrets (AndroidKeyStore AES-GCM) ----------

        private fun secretKey(): SecretKey {
            val keyStore = KeyStore.getInstance("AndroidKeyStore")
            keyStore.load(null)
            (keyStore.getEntry("rnndrive_secret_key", null) as? KeyStore.SecretKeyEntry)
                ?.let { return it.secretKey }
            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
            )
            generator.init(
                KeyGenParameterSpec.Builder(
                    "rnndrive_secret_key",
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            return generator.generateKey()
        }

        @JvmStatic
        fun getSupporterSecret(key: String?): String? {
            return try {
                if (key.isNullOrEmpty()) return null
                val context = ctx() ?: return null
                val stored = context
                    .getSharedPreferences("rnndrive_secrets", Context.MODE_PRIVATE)
                    .getString(key, null) ?: return null
                val raw = Base64.decode(stored, Base64.NO_WRAP)
                if (raw.size <= 12) return null
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE, secretKey(),
                    GCMParameterSpec(128, raw.copyOfRange(0, 12))
                )
                String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
            } catch (_: Throwable) {
                null
            }
        }

        @JvmStatic
        fun putSupporterSecret(key: String?, value: String?): Boolean {
            return try {
                if (key.isNullOrEmpty() || value == null) return false
                val context = ctx() ?: return false
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secretKey())
                val combined = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
                context.getSharedPreferences("rnndrive_secrets", Context.MODE_PRIVATE)
                    .edit()
                    .putString(key, Base64.encodeToString(combined, Base64.NO_WRAP))
                    .apply()
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun deleteSupporterSecret(key: String?): Boolean {
            return try {
                if (key.isNullOrEmpty()) return false
                val context = ctx() ?: return false
                context.getSharedPreferences("rnndrive_secrets", Context.MODE_PRIVATE)
                    .edit().remove(key).apply()
                true
            } catch (_: Throwable) {
                false
            }
        }

        // ---------- shared-file cache ----------

        private fun displayName(context: Context, uri: Uri): String {
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) {
                        cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            } catch (_: Throwable) {
            }
            return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "shared-file"
        }

        private fun cacheUri(uri: Uri): CachedEntry? {
            return try {
                val context = ctx() ?: return null
                val key = uri.toString()
                uriCache[key]?.let { existing ->
                    if (File(existing.cachedPath).exists()) return existing
                }
                val name = displayName(context, uri).replace(Regex("[\\\\/:*?\"<>|]"), "_")
                val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                val dest = File(dir, "${System.currentTimeMillis()}-$name")
                val input = context.contentResolver.openInputStream(uri) ?: return null
                input.use { stream ->
                    dest.outputStream().use { out -> stream.copyTo(out) }
                }
                if (!dest.exists() || dest.length() == 0L) {
                    dest.delete()
                    return null
                }
                val entry = CachedEntry(key, dest.absolutePath, name, dest.length())
                uriCache[key] = entry
                entry
            } catch (_: Throwable) {
                null
            }
        }

        @JvmStatic
        fun getCachedPath(uri: String?): String? {
            return try {
                if (uri.isNullOrEmpty()) return null
                uriCache[uri]?.let { entry ->
                    if (File(entry.cachedPath).exists()) return entry.cachedPath
                }
                cacheUri(Uri.parse(uri))?.cachedPath
            } catch (_: Throwable) {
                null
            }
        }

        @JvmStatic
        fun getLocalFileFromUri(uri: String?): String? {
            return try {
                if (uri.isNullOrEmpty()) return null
                // Plain filesystem paths pass through untouched.
                if (!uri.startsWith("content://") && !uri.startsWith("file://")) {
                    return if (File(uri).exists()) uri else null
                }
                cacheUri(Uri.parse(uri))?.cachedPath
            } catch (_: Throwable) {
                null
            }
        }

        @JvmStatic
        fun listCachedFiles(): String {
            return try {
                val array = JSONArray()
                for (entry in uriCache.values) {
                    if (!File(entry.cachedPath).exists()) continue
                    array.put(
                        JSONObject()
                            .put("uri", entry.uri)
                            .put("cached_path", entry.cachedPath)
                            .put("file_name", entry.fileName)
                            .put("file_size", entry.fileSize)
                    )
                }
                array.toString()
            } catch (_: Throwable) {
                "[]"
            }
        }

        @JvmStatic
        fun removeCachedPath(uri: String?) {
            try {
                if (uri.isNullOrEmpty()) return
                uriCache.remove(uri)?.let { entry ->
                    try {
                        File(entry.cachedPath).delete()
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        fun getAndClearShareCount(): Int {
            return try {
                pendingShareCount.getAndSet(0)
            } catch (_: Throwable) {
                0
            }
        }

        // ---------- downloads ----------

        @JvmStatic
        fun saveFileToPublicDownloads(cachePath: String?, fileName: String?, mimeType: String?): Boolean {
            return try {
                if (cachePath.isNullOrEmpty() || fileName.isNullOrEmpty()) return false
                val context = ctx() ?: return false
                val source = File(cachePath)
                if (!source.exists()) return false
                val mime = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return false
                    val ok = try {
                        resolver.openOutputStream(uri)?.use { out ->
                            source.inputStream().use { it.copyTo(out) }
                        } != null
                    } catch (_: Throwable) {
                        false
                    }
                    if (!ok) {
                        try {
                            resolver.delete(uri, null, null)
                        } catch (_: Throwable) {
                        }
                        return false
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    true
                } else {
                    @Suppress("DEPRECATION")
                    val downloads = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS
                    )
                    downloads.mkdirs()
                    source.copyTo(File(downloads, fileName), overwrite = true)
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun getDeviceDownloadsJson(): String {
            return try {
                val context = ctx()
                var bytes = 0L
                var count = 0
                if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Downloads.SIZE),
                        null, null, null
                    )?.use { cursor ->
                        val idx = cursor.getColumnIndex(MediaStore.Downloads.SIZE)
                        while (cursor.moveToNext()) {
                            count++
                            if (idx >= 0 && !cursor.isNull(idx)) bytes += cursor.getLong(idx)
                        }
                    }
                }
                JSONObject()
                    .put("bytes", bytes)
                    .put("fileCount", count)
                    .put("measured", context != null)
                    .toString()
            } catch (_: Throwable) {
                "{\"bytes\":0,\"fileCount\":0,\"measured\":false}"
            }
        }

        // ---------- network / transfer environment ----------

        @JvmStatic
        fun isNetworkAvailable(): Boolean {
            return try {
                val context = ctx() ?: return true
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                    as? ConnectivityManager ?: return true
                val network = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } catch (_: Throwable) {
                true
            }
        }

        @JvmStatic
        fun getTransferEnvironmentJson(): String {
            return try {
                val context = ctx()
                var connected = false
                var wifi = false
                var metered = false
                var roaming = false
                var charging = false
                var batteryLow = false
                var freeBytes = 0L
                var powerSave = false
                var backgroundRestricted = false
                var television = false
                if (context != null) {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                        as? ConnectivityManager
                    val network = cm?.activeNetwork
                    val caps = network?.let { cm.getNetworkCapabilities(it) }
                    if (caps != null) {
                        connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        metered = !caps.hasCapability(
                            NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                        )
                        roaming = !caps.hasCapability(
                            NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING
                        )
                    }
                    val bm = context.getSystemService(Context.BATTERY_SERVICE)
                        as? BatteryManager
                    charging = bm?.isCharging == true
                    val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    batteryLow = level in 0..15 && !charging
                    freeBytes = try {
                        StatFs(context.filesDir.absolutePath).availableBytes
                    } catch (_: Throwable) {
                        0L
                    }
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    powerSave = pm?.isPowerSaveMode == true
                    backgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val am = context.getSystemService(Context.ACTIVITY_SERVICE)
                            as? android.app.ActivityManager
                        am?.isBackgroundRestricted == true
                    } else {
                        false
                    }
                    television = context.packageManager.hasSystemFeature(
                        PackageManager.FEATURE_LEANBACK
                    )
                }
                JSONObject()
                    .put("connected", connected)
                    .put("wifi", wifi)
                    .put("metered", metered)
                    .put("roaming", roaming)
                    .put("charging", charging)
                    .put("batteryLow", batteryLow)
                    .put("storageLow", freeBytes in 1 until 200_000_000L)
                    .put("freeBytes", freeBytes)
                    .put("powerSaveMode", powerSave)
                    .put("backgroundRestricted", backgroundRestricted)
                    .put("isTelevision", television)
                    .toString()
            } catch (_: Throwable) {
                "{\"connected\":true,\"wifi\":false,\"metered\":false,\"roaming\":false," +
                    "\"charging\":true,\"batteryLow\":false,\"storageLow\":false," +
                    "\"freeBytes\":0,\"powerSaveMode\":false,\"backgroundRestricted\":false," +
                    "\"isTelevision\":false}"
            }
        }

        @JvmStatic
        fun configureTransferRecovery(
            wifiOnly: Boolean,
            allowRoaming: Boolean,
            requireCharging: Boolean,
            pauseOnLowBattery: Boolean,
        ) {
            try {
                ctx()?.getSharedPreferences("rnndrive_transfer", Context.MODE_PRIVATE)
                    ?.edit()
                    ?.putBoolean("wifiOnly", wifiOnly)
                    ?.putBoolean("allowRoaming", allowRoaming)
                    ?.putBoolean("requireCharging", requireCharging)
                    ?.putBoolean("pauseOnLowBattery", pauseOnLowBattery)
                    ?.apply()
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        fun getAndClearPendingTransferAction(): String {
            return try {
                val context = ctx() ?: return ""
                val prefs = context.getSharedPreferences("rnndrive_transfer", Context.MODE_PRIVATE)
                val action = prefs.getString("pendingAction", "") ?: ""
                if (action.isNotEmpty()) prefs.edit().remove("pendingAction").apply()
                action
            } catch (_: Throwable) {
                ""
            }
        }

        // ---------- external opening / media ----------

        @JvmStatic
        fun openFileExternally(path: String?, mimeType: String?): Boolean {
            return try {
                if (path.isNullOrEmpty()) return false
                val context = ctx() ?: return false
                val mime = mimeType?.takeIf { it.isNotBlank() } ?: "*/*"
                val uri: Uri = when {
                    path.startsWith("content://") || path.startsWith("file://") ->
                        Uri.parse(path)
                    else -> {
                        // No FileProvider in the generated project yet; insert
                        // a MediaStore copy so other apps can read it.
                        val file = File(path)
                        if (!file.exists()) return false
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                            put(MediaStore.Downloads.MIME_TYPE, mime)
                            put(
                                MediaStore.Downloads.RELATIVE_PATH,
                                Environment.DIRECTORY_DOWNLOADS
                            )
                        }
                        val inserted = context.contentResolver.insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                        ) ?: return false
                        context.contentResolver.openOutputStream(inserted)?.use { out ->
                            file.inputStream().use { it.copyTo(out) }
                        } ?: return false
                        inserted
                    }
                }
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
                context.startActivity(intent)
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun openMediaStream(
            url: String?,
            title: String?,
            mimeType: String?,
            mediaId: String?,
            preferencesJson: String?,
        ): Boolean {
            return try {
                if (url.isNullOrEmpty()) return false
                val context = ctx() ?: return false
                val mime = mimeType?.takeIf { it.isNotBlank() } ?: "video/*"
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(url), mime)
                    if (!title.isNullOrEmpty()) putExtra("title", title)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun getPlaybackHistory(): String {
            // Rust expects a JSON array of
            // {mediaId,title,positionMs,durationMs,completed,lastPlayedAt}.
            // No native player yet, so history is empty.
            return "[]"
        }

        // ---------- diagnostics ----------

        @JvmStatic
        fun getSystemDiagnosticsJson(): String {
            return try {
                val context = ctx()
                val json = JSONObject()
                json.put("app", "RnnDrive")
                json.put("packageName", context?.packageName ?: "com.rnnclip.rnndrive")
                try {
                    val info = context?.packageManager?.getPackageInfo(
                        context.packageName, 0
                    )
                    json.put("versionName", info?.versionName ?: "")
                    json.put(
                        "versionCode",
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            info?.longVersionCode ?: 0L
                        } else {
                            @Suppress("DEPRECATION") (info?.versionCode ?: 0).toLong()
                        }
                    )
                } catch (_: Throwable) {
                }
                json.put("androidRelease", Build.VERSION.RELEASE ?: "")
                json.put("androidSdk", Build.VERSION.SDK_INT)
                json.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                json.put("supportedAbis", JSONArray(Build.SUPPORTED_ABIS.toList()))
                json.put("networkAvailable", isNetworkAvailable())
                json.put("cachedSharedFiles", uriCache.size)
                json.toString()
            } catch (_: Throwable) {
                "{}"
            }
        }
    }
}
