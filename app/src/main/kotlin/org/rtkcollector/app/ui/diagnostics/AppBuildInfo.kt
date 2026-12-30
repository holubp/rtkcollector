package org.rtkcollector.app.ui.diagnostics

import android.content.Context
import java.time.Instant
import org.json.JSONObject
import org.rtkcollector.app.BuildConfig

data class AppBuildInfo(val label: String, val versionCode: Int, val utc: String, val revision: String, val distribution: String) {
    fun copyText(): String = "Label: $label\nVersion code: $versionCode\nPackaged UTC: $utc\n" +
        "Revision: $revision\nDistribution: $distribution"

    companion object {
        fun read(context: Context): AppBuildInfo {
            val json = runCatching { context.assets.open("rtk-build.json").bufferedReader().use { it.readText() } }.getOrNull()
            return parse(json, BuildConfig.VERSION_CODE, if (BuildConfig.FLAVOR == "googlePlay") "Google Play" else "Sideload")
        }

        fun parse(assetJson: String?, installedVersionCode: Int, distribution: String): AppBuildInfo {
            val safeDistribution = if (distribution == "Google Play") "Google Play" else "Sideload"
            val unknown = AppBuildInfo("unknown", installedVersionCode, "unknown", "unknown", safeDistribution)
            return runCatching {
                val json = JSONObject(requireNotNull(assetJson))
                val label = json.getString("label")
                val sha = json.getString("revision")
                val utc = json.getString("utc")
                require(label.matches(Regex("(?:development|1\\.0(?:-RC[1-9][0-9]*)?)")))
                require(sha.matches(Regex("[0-9a-f]{40}")))
                require(utc.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")))
                require(Instant.parse(utc).toString() == utc)
                AppBuildInfo(label, installedVersionCode, utc, sha.take(8), safeDistribution)
            }.getOrDefault(unknown)
        }
    }
}
