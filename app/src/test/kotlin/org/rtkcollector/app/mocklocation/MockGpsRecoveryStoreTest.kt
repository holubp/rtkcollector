package org.rtkcollector.app.mocklocation

import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MockGpsRecoveryStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun markerIsAnEmptyFlagPersistentAcrossInstances() {
        val dir = folder.newFolder()
        val original = MockGpsRecoveryStore { dir }
        assertFalse(original.isPending())
        original.markPending()
        assertEquals(0L, dir.listFiles()!!.single().length())
        val recreated = MockGpsRecoveryStore { dir }
        assertTrue(recreated.isPending())
        recreated.clearPending()
        recreated.clearPending()
        assertFalse(original.isPending())
    }

    @Test fun invalidMarkerDirectoryCannotSilentlyAllowAcquisition() {
        val file = folder.newFile()
        assertThrows(IOException::class.java) { MockGpsRecoveryStore { file }.markPending() }
    }
}
