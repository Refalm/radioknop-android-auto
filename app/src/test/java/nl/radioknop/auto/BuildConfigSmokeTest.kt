package nl.radioknop.auto

import org.junit.Assert.assertTrue
import org.junit.Test

class BuildConfigSmokeTest {
    @Test
    fun applicationIdMatchesOfficialNamespaceAndHasValidVersion() {
        assertTrue(BuildConfig.APPLICATION_ID.startsWith("nl.radioknop.auto"))
        assertTrue(
            "Expected SemVer versionName, got ${BuildConfig.VERSION_NAME}",
            BuildConfig.VERSION_NAME.matches(Regex("^\\d+\\.\\d+\\.\\d+([-.+].+)?$"))
        )
        assertTrue(BuildConfig.VERSION_CODE >= 1)
    }
}
