package org.rtkcollector.app.receiver

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FirmwareArchiveTest {
    @Test fun archiveComparisonOutcomeDoesNotDependOnDisplayText() {
        val installed = "R4.10Build25621"
        assertEquals(FirmwareArchiveOutcome.COMPARED,
            FirmwareArchive.compareResult(installed, listing("UM980_R4.10Build25621.pkg")).outcome)
        assertEquals(FirmwareArchiveOutcome.COMPARISON_UNAVAILABLE,
            FirmwareArchive.compareResult(installed, "not-json").outcome)
        assertEquals(FirmwareArchiveOutcome.COMPARISON_UNAVAILABLE,
            FirmwareArchive.compareResult("private unrecognized value", listing("UM980_R4.10Build25622.pkg")).outcome)
    }

    @Test
    fun `reports newer build in same series`() {
        val result = FirmwareArchive.compare("R4.10Build25621", listing("UM980_R4.10Build25622.pkg"))

        assertTrue(result.contains("newer", ignoreCase = true))
        assertTrue(result.contains("R4.10Build25622"))
    }

    @Test
    fun `numeric build comparison does not confuse prefixes`() {
        val result = FirmwareArchive.compare("R4.10Build25621", listing("UM980_R4.10Build2569.pkg"))

        assertTrue(result.contains("already", ignoreCase = true) || result.contains("no newer", ignoreCase = true))
    }

    @Test
    fun `ignores other series and malformed lookalikes`() {
        val result = FirmwareArchive.compare(
            "R4.10Build25621",
            listing("UM980_R4.11Build99999.pkg", "prefixUM980_R4.10Build99999.pkg", "UM980_R4.10Build99999.pkg.bak")
        )

        assertTrue(result.contains("no usable builds", ignoreCase = true))
    }

    @Test
    fun `reports unfamiliar installed version and unusable listing honestly`() {
        assertTrue(FirmwareArchive.compare("unknown", listing("UM980_R4.10Build25622.pkg")).contains("could not", ignoreCase = true))
        assertTrue(FirmwareArchive.compare("R4.10Build25621", "[]").contains("no usable", ignoreCase = true))
        assertTrue(FirmwareArchive.compare("R4.10Build25621", "not-json").contains("no usable", ignoreCase = true))
    }

    @Test
    fun `reports same or newer installed version`() {
        assertTrue(FirmwareArchive.compare("R4.10Build25622", listing("UM980_R4.10Build25622.pkg")).contains("already", ignoreCase = true))
        assertTrue(FirmwareArchive.compare("R4.10Build25623", listing("UM980_R4.10Build25622.pkg")).contains("already", ignoreCase = true))
    }

    private fun listing(vararg names: String): String = names.joinToString(prefix = "[", postfix = "]") {
        "{\"type\":\"file\",\"name\":\"$it\"}"
    }
}
