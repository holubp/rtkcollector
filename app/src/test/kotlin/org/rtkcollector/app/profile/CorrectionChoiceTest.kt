package org.rtkcollector.app.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CorrectionChoiceTest {
    @Test
    fun `temporary station survives restore and remaps only its caster owner`() {
        val temporary = CorrectionChoice.temporary(StationKey("caster", "Tubo"), 49.2, 16.4)
        val decoded = CorrectionChoice.temporaryFromJson(temporary.temporaryJson())
        assertEquals(temporary, decoded)
        val remapped = decoded.remapCaster("imported-caster")
        val caster = NtripCasterProfile("imported-caster", "New caster", host = "example.invalid")
        assertEquals(StationKey(caster.id, "Tubo"), remapped.key)
        assertEquals(decoded.source.id, remapped.source.id)
        assertEquals(16.4, resolveChoice(remapped, caster, caster.id).baseLonDeg)
        assertThrows(IllegalArgumentException::class.java) { resolveChoice(decoded, caster, null) }
        assertThrows(IllegalArgumentException::class.java) { resolveChoice(remapped, caster, "other-account") }
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionChoice.temporaryFromJson(temporary.temporaryJson().put("ggaUploadPolicy", "CURRENT_POSITION"))
        }
    }

    @Test
    fun `same station can reuse an existing save only with the same owner case and policy`() {
        val choice = CorrectionChoice.temporary(StationKey("owner", "TUBO"), null, null)
        val saved = choice.source.copy(id = "saved-one", name = "Preferred station")
        assertTrue(choice.matchesSavedPolicy(saved))
        assertFalse(choice.matchesSavedPolicy(saved.copy(casterProfileId = "second-account")))
        assertFalse(choice.matchesSavedPolicy(saved.copy(mountpoint = "tubo")))
        assertFalse(choice.matchesSavedPolicy(saved.copy(ggaUploadPolicy = "CURRENT_POSITION")))
        assertFalse(choice.matchesSavedPolicy(saved.copy(baseLatDeg = 49.2, baseLonDeg = 16.4)))
        assertThrows(IllegalArgumentException::class.java) { StationKey("owner", "TUBO/OTHER") }
    }
}
