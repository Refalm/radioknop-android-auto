package nl.radioknop.auto.playback

import android.content.pm.ProviderInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileInputStream
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArtworkContentProviderTest {

    @Test
    fun opensValidPngDescriptorForKnownIconKeysAndRejectsUnknown() {
        val authority = "nl.radioknop.auto.artwork"
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(ArtworkContentProvider::class.java)
            .create(info)
            .get()

        val validKeys = listOf("logo", "tab_recent", "tab_genres", "genre_radio")
        for (key in validKeys) {
            val uri = ArtworkContentProvider.uriForIcon(authority, key)
            assertEquals("image/png", provider.getType(uri))
            val pfd = provider.openFile(uri, "r")
            assertNotNull("Expected descriptor for $key", pfd)
            pfd!!.use { descriptor ->
                val bytes = FileInputStream(descriptor.fileDescriptor).readBytes()
                assertTrue("Expected PNG bytes for $key", bytes.size > 8)
                // PNG magic header: 89 50 4E 47
                assertEquals(0x89.toByte(), bytes[0])
                assertEquals(0x50.toByte(), bytes[1])
                assertEquals(0x4E.toByte(), bytes[2])
                assertEquals(0x47.toByte(), bytes[3])
            }
        }

        for (badKey in listOf("unknown", "../secret", "logo/../../etc/passwd")) {
            val badUri = ArtworkContentProvider.uriForIcon(authority, badKey)
            try {
                provider.openFile(badUri, "r")
                fail("Expected FileNotFoundException for $badKey")
            } catch (_: FileNotFoundException) {
                // expected
            }
        }
    }
}
