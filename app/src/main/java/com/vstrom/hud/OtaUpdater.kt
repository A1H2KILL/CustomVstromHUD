package com.vstrom.hud

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object OtaUpdater {

    private const val REPO = "A1H2KILL/CustomVstromHUD"
    private const val RELEASE_TAG = "latest-ota"
    private const val PREFS_NAME = "vstrom_ota_prefs"
    private const val KEY_GH_TOKEN = "github_read_token"
    private const val KEY_SKIPPED_STAMP = "skipped_ota_stamp"

    private var checkInProgress = false

    fun getLocalStamp(context: Context): String {
        val resId = context.resources.getIdentifier("ota_build_stamp", "string", context.packageName)
        return if (resId != 0) context.getString(resId) else "unknown"
    }

    fun saveToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GH_TOKEN, token.trim())
            .apply()
    }

    private fun getToken(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_GH_TOKEN, "") ?: ""
    }

    fun checkForUpdates(activity: Activity, manual: Boolean = false) {
        if (checkInProgress) return
        checkInProgress = true

        if (manual) {
            Toast.makeText(activity, "Checking GitHub for HUD update...", Toast.LENGTH_SHORT).show()
        }

        val appCtx = activity.applicationContext
        val localStamp = getLocalStamp(appCtx)

        thread(name = "VStromOtaCheck") {
            try {
                val apiUrl = "https://api.github.com/repos/$REPO/releases/tags/$RELEASE_TAG"
                val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "VStromHUD-OTA")
                    val tok = getToken(appCtx)
                    if (tok.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $tok")
                    }
                }

                val code = conn.responseCode
                if (code == 404 || code == 401) {
                    if (manual) {
                        activity.runOnUiThread {
                            promptForPrivateRepoToken(activity)
                        }
                    }
                    return@thread
                }

                if (code != 200) {
                    if (manual) {
                        activity.runOnUiThread {
                            Toast.makeText(activity, "OTA check HTTP $code", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@thread
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val remoteStamp = json.optString("name", "").trim()
                val releaseNotes = json.optString("body", "New HUD build available.")
                val assets = json.optJSONArray("assets")

                var apkApiUrl = ""
                var apkBrowserUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val assetName = asset.optString("name", "")
                        if (assetName.endsWith(".apk")) {
                            apkApiUrl = asset.optString("url", "")
                            apkBrowserUrl = asset.optString("browser_download_url", "")
                            break
                        }
                    }
                }

                if (remoteStamp.isEmpty() || (apkApiUrl.isEmpty() && apkBrowserUrl.isEmpty())) {
                    if (manual) {
                        activity.runOnUiThread {
                            Toast.makeText(activity, "No OTA APK asset found yet.", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@thread
                }

                val skipped = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_SKIPPED_STAMP, "") ?: ""

                if (remoteStamp == localStamp || (!manual && remoteStamp == skipped)) {
                    if (manual) {
                        activity.runOnUiThread {
                            Toast.makeText(activity, "HUD is up to date ($localStamp)", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@thread
                }

                activity.runOnUiThread {
                    if (activity.isFinishing) return@runOnUiThread
                    AlertDialog.Builder(activity)
                        .setTitle("VStrom HUD Update Ready")
                        .setMessage("New build: $remoteStamp\nCurrent: $localStamp\n\n$releaseNotes")
                        .setPositiveButton("Install Now") { _, _ ->
                            downloadAndInstall(activity, apkApiUrl, apkBrowserUrl)
                        }
                        .setNegativeButton("Later") { _, _ ->
                            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit()
                                .putString(KEY_SKIPPED_STAMP, remoteStamp)
                                .apply()
                        }
                        .show()
                }
            } catch (e: Exception) {
                if (manual) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, "OTA error: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                checkInProgress = false
            }
        }
    }

    private fun promptForPrivateRepoToken(activity: Activity) {
        if (activity.isFinishing) return
        val input = EditText(activity).apply {
            hint = "github_pat_... (or make repo Public)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(activity)
            .setTitle("Private Repo OTA Access")
            .setMessage("CustomVstromHUD is private. Make the repo Public on GitHub OR paste a read-only GitHub token once to enable OTA updates:")
            .setView(input)
            .setPositiveButton("Save & Retry") { _, _ ->
                val tok = input.text.toString().trim()
                if (tok.isNotEmpty()) {
                    saveToken(activity, tok)
                    checkForUpdates(activity, manual = true)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun downloadAndInstall(activity: Activity, apiAssetUrl: String, browserUrl: String) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "Enable 'Install unknown apps' for VStrom HUD, then tap Update again.", Toast.LENGTH_LONG).show()
            val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${activity.packageName}")
            }
            activity.startActivity(permIntent)
            return
        }

        Toast.makeText(activity, "Downloading OTA update...", Toast.LENGTH_SHORT).show()
        val appCtx = activity.applicationContext
        val token = getToken(appCtx)

        thread(name = "VStromOtaDownload") {
            try {
                val targetUrl = if (token.isNotEmpty() && apiAssetUrl.isNotEmpty()) apiAssetUrl else browserUrl
                val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "VStromHUD-OTA")
                    if (token.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("Accept", "application/octet-stream")
                    }
                }

                if (conn.responseCode != 200) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, "Download failed (HTTP ${conn.responseCode})", Toast.LENGTH_LONG).show()
                    }
                    return@thread
                }

                val otaDir = File(appCtx.cacheDir, "ota").apply { mkdirs() }
                val apkFile = File(otaDir, "VStromHUD-ota.apk")
                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        input.copyTo(output)
                    }
                }

                activity.runOnUiThread {
                    launchApkInstaller(activity, apkFile)
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "OTA download error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun launchApkInstaller(activity: Activity, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(installIntent)
    }
}