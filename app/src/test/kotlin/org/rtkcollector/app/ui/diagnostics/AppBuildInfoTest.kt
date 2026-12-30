package org.rtkcollector.app.ui.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure contract: parse(assetJson, installedVersionCode, distribution), without Android IO. */
class AppBuildInfoTest {
    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val utc = "2026-12-30T12:34:56Z"

    private fun record(label: String, revision: String = sha, time: String = utc) =
        """{"label":"$label","revision":"$revision","utc":"$time"}"""

    @Test
    fun sameVersionCodeDistinctLabels() {
        val builds = listOf("1.0-RC19", "1.0-RC20").map {
            AppBuildInfo.parse(record(it), 20, "Sideload")
        }
        assertEquals(listOf("1.0-RC19", "1.0-RC20"), builds.map { it.label })
        assertEquals(listOf(20, 20), builds.map { it.versionCode })
    }

    @Test
    fun copyIsAllowlisted() {
        val json = """{"label":"1.0-RC20","revision":"$sha","utc":"$utc","extra":"DO_NOT_COPY"}"""
        val info = AppBuildInfo.parse(json, 20, "Google Play")
        assertEquals(
            "Label: 1.0-RC20\nVersion code: 20\nPackaged UTC: $utc\n" +
                "Revision: 01234567\nDistribution: Google Play",
            info.copyText(),
        )
    }

    @Test
    fun absentOrInvalidMetadataIsHonestUnknown() {
        val records = listOf(
            null,
            "not json",
            """{"label":"1.0-RC20"}""",
            record("1.0-RC20", revision = "bad"),
            record("1.0-RC20", time = "2026-02-30T12:34:56Z"),
            record("1.0-RC20", time = "2026-12-30T12:34:56+01:00"),
            record("1.0-RC20\\nInjected: value"),
        )
        for (json in records) {
            val info = AppBuildInfo.parse(json, 20, "Sideload")
            assertEquals("unknown", info.label)
            assertEquals(
                "Label: unknown\nVersion code: 20\nPackaged UTC: unknown\n" +
                    "Revision: unknown\nDistribution: Sideload",
                info.copyText(),
            )
        }
    }

    @Test
    fun developmentIdentityDoesNotInventPackagingStamp() {
        val info = AppBuildInfo.parse(null, 20, "Google Play")
        assertEquals("unknown", info.label)
        assertEquals(
            "Label: unknown\nVersion code: 20\nPackaged UTC: unknown\n" +
                "Revision: unknown\nDistribution: Google Play",
            info.copyText(),
        )
    }

    @Test
    fun packagedDevelopmentIdentityUsesItsStamp() {
        val info = AppBuildInfo.parse(record("development"), 20, "Sideload")
        assertEquals("development", info.label)
        assertEquals(
            "Label: development\nVersion code: 20\nPackaged UTC: $utc\n" +
                "Revision: 01234567\nDistribution: Sideload",
            info.copyText(),
        )
    }
}
