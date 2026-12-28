package org.rtkcollector.app.receiver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.rtkcollector.app.ui.receiver.FirmwareConnection
import org.rtkcollector.app.ui.receiver.FirmwareHomeEvidence

class FirmwareHomeAdvisoryTest {
    @Test
    fun sameSeriesNewerListingProducesStructuredAdvisory() {
        val result = FirmwareArchive.compareResult("R4.10Build25621", """
            [{"type":"file","name":"UM980_R4.10Build25622.pkg"},
             {"type":"file","name":"UM980_R4.11Build99999.pkg"}]
        """.trimIndent())
        assertEquals(Um980ListedFirmware("R4.10Build25621", "R4.10Build25622"), result.update)
        assertTrue(result.message.contains("does not establish compatibility"))
        assertNull(FirmwareArchive.compareResult("R4.10Build25622", "[]").update)
    }

    @Test
    fun advisoryIsConnectionScopedWhilePermanentSuppressionIsInstalledVersionScoped() {
        val connection = FirmwareConnection("usb-fixture", 1)
        val evidence = FirmwareHomeEvidence(connection, Um980ListedFirmware("R4.10Build1", "R4.10Build2"))
        assertTrue(evidence.eligible(connection, null, emptySet()))
        assertFalse(evidence.eligible(connection, evidence, emptySet()))
        assertFalse(evidence.eligible(connection.copy(generation = 2), null, emptySet()))
        assertFalse(evidence.eligible(null, null, emptySet()))
        assertFalse(evidence.eligible(connection, null, setOf("R4.10Build1")))
        assertTrue(evidence.copy(update = Um980ListedFirmware("R4.10Build2", "R4.10Build3"))
            .eligible(connection, evidence, setOf("R4.10Build1")))
    }
}
