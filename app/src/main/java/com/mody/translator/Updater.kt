package com.mody.translator

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL

/** Installs the newest release of this app from its GitHub repository. All calls here block. */
object Updater {
    const val ACTION_RESULT = "com.mody.translator.INSTALL_RESULT"
    private const val REPO = "mody4fb/translator"

    class Release(val version: Long, val url: String)

    /** Null when there is no release yet, or the repository is not public. */
    fun latest(): Release? {
        val json = try {
            open("https://api.github.com/repos/$REPO/releases/latest").inputStream
                .bufferedReader().use { JSONObject(it.readText()) }
        } catch (e: FileNotFoundException) {
            return null
        }
        val version = json.getString("tag_name").substringAfterLast('.').toLongOrNull() ?: return null
        val assets = json.getJSONArray("assets")
        val url = (0 until assets.length())
            .map { assets.getJSONObject(it).getString("browser_download_url") }
            .firstOrNull { it.startsWith("https://github.com/$REPO/") && it.endsWith(".apk") }
            ?: return null
        return Release(version, url)
    }

    /** Android itself refuses the file unless it is signed with the same key as this app. */
    fun install(context: Context, release: Release) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app.apk", 0, -1).use { out ->
                    open(release.url).inputStream.use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(ACTION_RESULT).setPackage(context.packageName)
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(
                    context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable
                )
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 30_000
        useCaches = false
    }
}
