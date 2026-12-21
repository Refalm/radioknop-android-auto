package nl.radioknop.auto.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class StationInfoActionsTest {

    @Test
    fun parseSafeWebsiteUriAcceptsHttpAndHttpsUrls() {
        assertEquals(
            "https://www.nporadio2.nl/live",
            parseSafeWebsiteUri("  https://www.nporadio2.nl/live  ")?.toString()
        )
        assertEquals(
            "http://example.nl/radio",
            parseSafeWebsiteUri("http://example.nl/radio")?.toString()
        )
    }

    @Test
    fun parseSafeWebsiteUriPrependsHttpsForSchemelessDomain() {
        assertEquals(
            "https://www.nporadio2.nl",
            parseSafeWebsiteUri("www.nporadio2.nl")?.toString()
        )
    }

    @Test
    fun parseSafeWebsiteUriRejectsBlankAndUnsafeSchemes() {
        assertNull(parseSafeWebsiteUri(""))
        assertNull(parseSafeWebsiteUri("   "))
        assertNull(parseSafeWebsiteUri("javascript:alert(1)"))
        assertNull(parseSafeWebsiteUri("file:///etc/passwd"))
        assertNull(parseSafeWebsiteUri("intent://scan/#Intent;end"))
        assertNull(parseSafeWebsiteUri("mailto:radio@example.nl"))
        assertNull(parseSafeWebsiteUri("https://"))
    }

    @Test
    fun isTrackArtworkUriMatchesOnlyTrackContentUris() {
        assertTrue(
            isTrackArtworkUri(Uri.parse("content://nl.radioknop.auto.artwork/track/${"a".repeat(32)}"))
        )
        assertFalse(
            isTrackArtworkUri(Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"a".repeat(32)}"))
        )
        assertFalse(
            isTrackArtworkUri(Uri.parse("content://nl.radioknop.auto.artwork/icon/logo"))
        )
        assertFalse(
            isTrackArtworkUri(Uri.parse("https://example.nl/track/abc"))
        )
        assertFalse(isTrackArtworkUri(null))
    }

    @Test
    @Config(sdk = [33])
    fun copyToClipboardWritesPlainTextToSystemClipboard() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        copyToClipboard(
            context = context,
            label = "Stream-URL",
            text = "https://icecast.omroep.nl/radio2-bb-mp3",
            copiedMessage = "Gekopieerd"
        )

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            "https://icecast.omroep.nl/radio2-bb-mp3",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )
    }

    @Test
    fun openWebsiteInBrowserLaunchesBrowsableViewIntentForValidUrl() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as android.app.Application

        val opened = openWebsiteInBrowser(context, "https://www.nporadio2.nl")

        assertTrue(opened)
        val launched: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull(launched)
        assertEquals(Intent.ACTION_VIEW, launched?.action)
        assertEquals(Uri.parse("https://www.nporadio2.nl"), launched?.data)
        assertTrue(launched?.hasCategory(Intent.CATEGORY_BROWSABLE) == true)
    }

    @Test
    fun openWebsiteInBrowserRejectsUnsafeUrlWithoutLaunchingActivity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as android.app.Application

        val opened = openWebsiteInBrowser(context, "javascript:alert(1)")

        assertFalse(opened)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun aboutLinksAreValidAndLaunchBrowsableIntents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as android.app.Application

        assertTrue(openWebsiteInBrowser(context, RADIOKNOP_WEBSITE_URL))
        val websiteIntent = shadowOf(app).nextStartedActivity
        assertEquals(Uri.parse("https://www.radioknop.nl"), websiteIntent?.data)
        assertTrue(websiteIntent?.hasCategory(Intent.CATEGORY_BROWSABLE) == true)

        assertTrue(openWebsiteInBrowser(context, RADIOKNOP_TELEGRAM_URL))
        val telegramIntent = shadowOf(app).nextStartedActivity
        assertEquals(Uri.parse("https://t.me/radioknop"), telegramIntent?.data)
        assertTrue(telegramIntent?.hasCategory(Intent.CATEGORY_BROWSABLE) == true)

        assertTrue(openWebsiteInBrowser(context, RADIOKNOP_GITHUB_URL))
        val githubIntent = shadowOf(app).nextStartedActivity
        assertEquals(Uri.parse("https://github.com/radioknop/radioknop-android-auto"), githubIntent?.data)
        assertTrue(githubIntent?.hasCategory(Intent.CATEGORY_BROWSABLE) == true)
    }
}
