package org.rtkcollector.app.ui.diagnostics

/** Temporary interface shell for hosted behavioral RED tests. */
class AppBuildInfo(val label: String, val versionCode: Int) {
    fun copyText(): String = ""

    companion object {
        fun parse(assetJson: String?, installedVersionCode: Int, distribution: String): AppBuildInfo =
            AppBuildInfo("unknown", installedVersionCode)
    }
}
