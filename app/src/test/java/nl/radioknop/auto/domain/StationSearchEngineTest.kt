package nl.radioknop.auto.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StationSearchEngineTest {

    private val engine = StationSearchEngine()
    private val parser = StationCatalogParser()

    private val sampleCatalog = parser.parse(
        """
        {
          "jazz": [
            {
              "name": "Sublime Smooth",
              "description": "Zachte soul en swing.",
              "url": "https://stream.example.nl/sublime-smooth",
              "website": ""
            },
            {
              "name": "Jazz FM",
              "description": "Klassieke jazz.",
              "url": "https://stream.example.nl/jazz-fm",
              "website": ""
            }
          ],
          "nieuws": [
            {
              "name": "NPO Radio 1",
              "description": "Nieuws, sport en achtergronden.",
              "url": "https://icecast.omroep.nl/radio1-bb-mp3",
              "website": ""
            }
          ],
          "pop": [
            {
              "name": "Late Night Jazz Club",
              "description": "Avondmuziek.",
              "url": "https://stream.example.nl/late-night-jazz",
              "website": ""
            },
            {
              "name": "Vibe FM",
              "description": "Pop met een vleugje jazz.",
              "url": "https://stream.example.nl/vibe-fm",
              "website": ""
            }
          ]
        }
        """.trimIndent()
    )

    @Test
    fun ranksExactAndPrefixNameMatchesAboveContainsAndDescription() {
        val results = engine.search(sampleCatalog, "jazz")

        assertEquals(
            listOf("Jazz FM", "Late Night Jazz Club", "Sublime Smooth", "Vibe FM"),
            results.map { it.name }
        )
    }

    @Test
    fun returnsEmptyListForBlankOrUnmatchedQuery() {
        assertTrue(engine.search(sampleCatalog, "   ").isEmpty())
        assertTrue(engine.search(sampleCatalog, "nietbestaand12345").isEmpty())
    }

    @Test
    fun resolveVoiceQueryMatchesStationNameFirstAndFallsBackToGenre() {
        val npo = engine.resolveVoiceQuery(sampleCatalog, "NPO Radio 1")
        assertEquals("NPO Radio 1", npo?.name)

        val jazzGenre = engine.resolveVoiceQuery(sampleCatalog, "jazz")
        assertEquals("Jazz FM", jazzGenre?.name)

        val pureGenre = engine.resolveVoiceQuery(sampleCatalog, "nieuws")
        assertEquals("NPO Radio 1", pureGenre?.name)

        val unknown = engine.resolveVoiceQuery(sampleCatalog, "nonexistent")
        assertNull(unknown)
    }

    @Test
    fun resolveVoiceQueryHandlesSpeelNpoRadio1WithoutStrippingRadioPrematurely() {
        val result = engine.resolveVoiceQuery(sampleCatalog, "Speel NPO Radio 1 op RADIOKNOP")
        assertEquals("NPO Radio 1", result?.name)
    }
}
