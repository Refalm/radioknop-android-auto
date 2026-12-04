package nl.radioknop.auto.playback

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyHeaders
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class StreamMetadataExtractorTest {

    @Test
    fun extractsTitleFromIcyInfo() {
        val metadata = Metadata(IcyInfo(ByteArray(0), "Coldplay - Clocks", null))

        val result = StreamMetadataExtractor.extract(metadata, stationName = "NPO 3FM")

        assertEquals(StreamMetadataResult.Title("Coldplay - Clocks"), result)
    }

    @Test
    fun extractsProgramOrCommercialTextFromIcyInfo() {
        val metadata = Metadata(IcyInfo(ByteArray(0), "  De   middagshow  ", null))

        val result = StreamMetadataExtractor.extract(metadata, stationName = "NPO Radio 1")

        assertEquals(StreamMetadataResult.Title("De middagshow"), result)
    }

    @Test
    fun clearsTitleWhenIcyInfoIsBlankNoiseOrMatchesStationName() {
        for (raw in listOf("", "   ", "-", " - ", "—", "NPO 3FM", "npo 3fm")) {
            val metadata = Metadata(IcyInfo(ByteArray(0), raw, null))
            val result = StreamMetadataExtractor.extract(metadata, stationName = "NPO 3FM")
            assertEquals("Expected Cleared for '$raw'", StreamMetadataResult.Cleared, result)
        }
    }

    @Test
    fun ignoresNonTrackMetadataSuchAsIcyHeaders() {
        val headers = IcyHeaders(192_000, "Pop", "NPO 3FM", "https://www.3fm.nl", false, 16000)
        val metadata = Metadata(headers)

        val result = StreamMetadataExtractor.extract(metadata, stationName = "NPO 3FM")

        assertEquals(StreamMetadataResult.NoChange, result)
    }

    @Test
    fun combinesArtistAndTitleFromVorbisComments() {
        val metadata = Metadata(
            VorbisComment("ARTIST", "Queen"),
            VorbisComment("TITLE", "Bohemian Rhapsody")
        )

        val result = StreamMetadataExtractor.extract(metadata, stationName = "NPO Radio 2")

        assertEquals(StreamMetadataResult.Title("Queen - Bohemian Rhapsody"), result)
    }

    @Test
    fun extractsTitleOnlyFromVorbisCommentWithoutDuplicatingArtist() {
        val metadata = Metadata(
            VorbisComment("ARTIST", "Queen"),
            VorbisComment("TITLE", "Queen - Don't Stop Me Now")
        )

        val result = StreamMetadataExtractor.extract(metadata, stationName = "NPO Radio 2")

        assertEquals(StreamMetadataResult.Title("Queen - Don't Stop Me Now"), result)
    }

    @Test
    fun combinesArtistAndTitleFromId3TextFrames() {
        val metadata = Metadata(
            TextInformationFrame("TPE1", null, listOf("De Staat")),
            TextInformationFrame("TIT2", null, listOf("Witch Doctor"))
        )

        val result = StreamMetadataExtractor.extract(metadata, stationName = "KINK")

        assertEquals(StreamMetadataResult.Title("De Staat - Witch Doctor"), result)
    }

    @Test
    fun sanitizeReturnsNullForPlaceholders() {
        assertNull(StreamMetadataExtractor.sanitizeStreamTitle(" - ", "NPO 3FM"))
        assertNull(StreamMetadataExtractor.sanitizeStreamTitle("NPO 3FM", "NPO 3FM"))
        assertTrue(StreamMetadataExtractor.sanitizeStreamTitle("Reclameblok", "NPO 3FM") == "Reclameblok")
    }
}
