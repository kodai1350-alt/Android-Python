package com.pythonrunner.app.update

import org.json.JSONArray
import org.json.JSONObject

/** A published version of the app: its tag, and the APK with the size and SHA-256 GitHub gives for it. */
data class Release(val tag: String, val publishedAt: String, val url: String, val size: Long, val sha256: String?)

/** Finds the version to update to in GitHub's list of releases. */
object Releases {
    const val LIST_URL = "https://api.github.com/repos/kodai1350-alt/Android-Python/releases?per_page=30"
    private const val DOWNLOADS = "https://github.com/kodai1350-alt/Android-Python/releases/download/"

    /**
     * The newest release published after [current] (the installed versionName), or null when there is none.
     * Trial versions (a "-" in the name) are offered only to someone who runs one. A build that was never
     * published ("-dev") is never updated.
     */
    fun newer(json: String, current: String): Release? {
        if (current.endsWith("-dev")) return null
        val all = JSONArray(json).let { list -> (0 until list.length()).map { list.getJSONObject(it) } }.filter { !it.optBoolean("draft") }
        // ISO dates in UTC: their text order is their time order.
        val installedAt = all.firstOrNull { it.optString("tag_name") == "v$current" }?.optString("published_at") ?: ""
        val trials = '-' in current
        return all.filter { trials || !it.optBoolean("prerelease") }
            .mapNotNull(::release)
            .filter { it.tag != "v$current" && it.publishedAt > installedAt }
            .maxByOrNull { it.publishedAt }
    }

    private fun release(json: JSONObject): Release? {
        val assets = json.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") && it.optString("browser_download_url").startsWith(DOWNLOADS) }
            ?: return null
        val tag = json.optString("tag_name").takeIf { TAG.matches(it) } ?: return null
        val digest = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
        return Release(tag, json.optString("published_at"), apk.optString("browser_download_url"), apk.optLong("size"), digest)
    }

    /** The tag names the downloaded file, so it must be a plain name. */
    private val TAG = Regex("v[0-9A-Za-z][0-9A-Za-z._-]*")
}
