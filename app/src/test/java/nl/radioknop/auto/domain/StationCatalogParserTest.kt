package nl.radioknop.auto.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StationCatalogParserTest {

    private val parser = StationCatalogParser()

    @Test
    fun parsesValidApiJsonAndSortsGenresAlphabetically() {
        val json = """
            {
              "rock": [
                {
                  "name": "Arrow Classic Rock",
                  "description": "Klassieke rock.",
                  "url": "https://stream.player.arrow.nl/arrow",
                  "website": "https://www.arrow.nl"
                }
              ],
              "hollands": [
                {
                  "name": "RadioNL",
                  "description": "Nederlandstalige hits.",
                  "url": "https://stream.radionl.fm/radionl",
                  "website": "https://www.radionl.fm"
                }
              ]
            }
        """.trimIndent()

        val catalog = parser.parse(json)

        assertEquals(listOf("hollands", "rock"), catalog.genres.map { it.id })
        assertEquals(listOf("Hollands", "Rock"), catalog.genres.map { it.displayName })
        val radioNl = catalog.genres.first().stations.first()
        assertEquals("RadioNL", radioNl.name)
        assertEquals("Nederlandstalige hits.", radioNl.description)
        assertEquals("https://stream.radionl.fm/radionl", radioNl.streamUrl)
        assertEquals("https://www.radionl.fm", radioNl.website)
        assertEquals("hollands", radioNl.genreId)
    }

    @Test
    fun skipsMalformedEntriesWithoutFailingCatalog() {
        val json = """
            {
              "ambient": [
                {
                  "name": "Valid Ambient",
                  "description": "Rustig.",
                  "url": "https://stream.example.com/ambient",
                  "website": "https://example.com"
                },
                {
                  "name": "",
                  "description": "Missing name",
                  "url": "https://stream.example.com/noname"
                },
                {
                  "name": "Missing URL",
                  "description": "No url",
                  "url": "   "
                },
                {
                  "name": "Bad Scheme",
                  "description": "Unsafe",
                  "url": "javascript:alert(1)"
                }
              ],
              "broken_only": [
                {
                  "name": "No Url",
                  "url": ""
                }
              ]
            }
        """.trimIndent()

        val catalog = parser.parse(json)

        assertEquals(1, catalog.genres.size)
        assertEquals("ambient", catalog.genres.first().id)
        assertEquals(1, catalog.genres.first().stations.size)
        assertEquals("Valid Ambient", catalog.genres.first().stations.first().name)
    }

    @Test
    fun deduplicatesStationsAcrossGenresByNormalizedUrl() {
        val json = """
            {
              "ambient": [
                {
                  "name": "Chill FM",
                  "description": "Rustig.",
                  "url": "https://Example.com/stream/",
                  "website": "https://example.com"
                }
              ],
              "lounge": [
                {
                  "name": "Chill FM",
                  "description": "Rustig.",
                  "url": "https://example.com/stream",
                  "website": "https://example.com"
                }
              ]
            }
        """.trimIndent()

        val catalog = parser.parse(json)

        assertEquals(2, catalog.genres.size)
        val ambientStation = catalog.genres.first { it.id == "ambient" }.stations.first()
        val loungeStation = catalog.genres.first { it.id == "lounge" }.stations.first()
        assertEquals(ambientStation.id, loungeStation.id)
        assertEquals(1, catalog.uniqueStations.size)
        assertEquals(1, catalog.stationsById.size)
        assertNotEquals("", ambientStation.id)
    }

    @Test
    fun allowsBothHttpAndHttpsStreams() {
        val json = """
            {
              "nieuws": [
                {
                  "name": "HTTP Stream",
                  "description": "Plain http.",
                  "url": "http://icecast.example.nl/live.mp3",
                  "website": ""
                },
                {
                  "name": "HTTPS Stream",
                  "description": "Secure https.",
                  "url": "https://icecast.example.nl/secure.mp3",
                  "website": ""
                }
              ]
            }
        """.trimIndent()

        val catalog = parser.parse(json)

        val urls = catalog.uniqueStations.map { it.streamUrl }
        assertTrue(urls.contains("http://icecast.example.nl/live.mp3"))
        assertTrue(urls.contains("https://icecast.example.nl/secure.mp3"))
    }

    @Test
    fun deduplicatesDuplicateUrlsWithinSameGenre() {
        val json = """
            {
              "rock": [
                {"name": "Arrow Rock", "description": "First", "url": "https://Stream.Example.nl/arrow/", "website": ""},
                {"name": "Arrow Rock Dup", "description": "Second", "url": "https://stream.example.nl/arrow", "website": ""}
              ]
            }
        """.trimIndent()

        val catalog = parser.parse(json)

        assertEquals(1, catalog.genres.first().stations.size)
        assertEquals("Arrow Rock", catalog.genres.first().stations.first().name)
    }
}
