package nl.radioknop.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildConfigSmokeTest {
    @Test
    fun applicationIdMatchesOfficialNamespace() {
        assertTrue(BuildConfig.APPLICATION_ID.startsWith("nl.radioknop.auto"))
        assertEquals("1.0.0", BuildConfig.VERSION_NAME)
    }
}
