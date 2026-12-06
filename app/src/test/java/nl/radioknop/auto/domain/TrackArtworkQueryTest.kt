package nl.radioknop.auto.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrackArtworkQueryTest {

    @Test
    fun parsesArtistAndTitleAcrossCommonSeparatorsAndCleansSuffixes() {
        val q1 = TrackQueryParser.parse("Queen - Bohemian Rhapsody (Radio Edit)", "NPO Radio 2")
        val q2 = TrackQueryParser.parse("queen – Bohemian Rhapsody [Live]", "NPO Radio 2")
        assertNotNull(q1)
        assertEquals("Queen", q1!!.artist)
        assertEquals("Bohemian Rhapsody", q1.title)
        assertEquals("Queen Bohemian Rhapsody", q1.searchTerm)
        assertEquals(q1.cacheHash, q2?.cacheHash)
        assertEquals(32, q1.cacheHash.length)
    }

    @Test
    fun rejectsNonTrackMetadataNoiseUrlsAndStationNames() {
        val rejected = listOf(
            null, "", "   ", "Just A Single Phrase",
            "NPO Radio 1 - Nieuws", "Verkeer - A1 file", "Reclame - Koop nu",
            "Commercial - Promo", "Station ID - Jingle", "Unknown - Onbekend",
            "NPO Radio 2 - NPO Radio 2", "Visit https://www.1.fm - Chill",
            "www.radioknop.nl - Listen live", "A - B"
        )
        for (raw in rejected) {
            assertNull("Expected null for '$raw'", TrackQueryParser.parse(raw, "NPO Radio 2"))
        }
    }

    @Test
    fun matchesItunesResultUpscalesTo512AndRejectsNonHttpsOrMismatch() {
        val query = TrackQueryParser.parse("Queen - Bohemian Rhapsody")!!
        val json = """
            {
              "resultCount": 2,
              "results": [
                {
                  "artistName": "Totally Different Band",
                  "trackName": "Unrelated Song",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/wrong/100x100bb.jpg"
                },
                {
                  "artistName": "Queen",
                  "trackName": "Bohemian Rhapsody (Remastered 2011)",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/right/100x100bb.jpg"
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/right/512x512bb.jpg",
            TrackArtworkMatcher.findItunesArtworkUrl(json, query)
        )

        val httpOnly = """{"results":[{"artistName":"Queen","trackName":"Bohemian Rhapsody","artworkUrl100":"http://insecure.example/100x100bb.jpg"}]}"""
        assertNull(TrackArtworkMatcher.findItunesArtworkUrl(httpOnly, query))
    }

    @Test
    fun matchesDeezerResultPrefersCoverBigAndFallsBackToMedium() {
        val query = TrackQueryParser.parse("Daft Punk - Get Lucky")!!
        val json = """
            {
              "data": [
                {
                  "title": "Get Lucky (feat. Pharrell Williams)",
                  "artist": { "name": "Daft Punk" },
                  "album": {
                    "cover_big": "https://e-cdns-images.dzcdn.net/images/cover/abc/500x500.jpg",
                    "cover_medium": "https://e-cdns-images.dzcdn.net/images/cover/abc/250x250.jpg"
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/abc/500x500.jpg",
            TrackArtworkMatcher.findDeezerArtworkUrl(json, query)
        )

        val mediumFallbackJson = """
            {
              "data": [
                {
                  "title": "Get Lucky",
                  "artist": { "name": "Daft Punk" },
                  "album": {
                    "cover_big": "http://insecure.example/500x500.jpg",
                    "cover_medium": "https://e-cdns-images.dzcdn.net/images/cover/abc/250x250.jpg"
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/abc/250x250.jpg",
            TrackArtworkMatcher.findDeezerArtworkUrl(mediumFallbackJson, query)
        )
    }

    @Test
    fun supportsEmDashAndPipeSeparatorsAndHandlesMalformedJson() {
        val emDash = TrackQueryParser.parse("Fleetwood Mac — Dreams")
        val pipe = TrackQueryParser.parse("Fleetwood Mac | Dreams")
        assertNotNull(emDash)
        assertEquals(emDash!!.cacheHash, pipe?.cacheHash)
        assertNull(TrackArtworkMatcher.findItunesArtworkUrl("{not-valid-json", emDash))
        assertNull(TrackArtworkMatcher.findDeezerArtworkUrl("", emDash))
    }

    @Test
    fun preservesUnicodeLettersForNonLatinScriptsAndNonDecomposingLatin() {
        val cyrillic1 = TrackQueryParser.parse("Кино - Группа крови")!!
        val cyrillic2 = TrackQueryParser.parse("Земфира - Искала")!!
        assertNotEquals(cyrillic1.cacheHash, cyrillic2.cacheHash)

        val itunesJson = """
            {
              "results": [
                {
                  "artistName": "Кино",
                  "trackName": "Группа крови",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/kino/100x100bb.jpg"
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/kino/512x512bb.jpg",
            TrackArtworkMatcher.findItunesArtworkUrl(itunesJson, cyrillic1)
        )
        assertNull(TrackArtworkMatcher.findItunesArtworkUrl(itunesJson, cyrillic2))

        val deezerJson = """
            {
              "data": [
                {
                  "title": "Искала",
                  "artist": { "name": "Земфира" },
                  "album": {
                    "cover_big": "https://e-cdns-images.dzcdn.net/images/cover/zemfira/500x500.jpg"
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/zemfira/500x500.jpg",
            TrackArtworkMatcher.findDeezerArtworkUrl(deezerJson, cyrillic2)
        )
        assertNull(TrackArtworkMatcher.findDeezerArtworkUrl(deezerJson, cyrillic1))

        val mo = TrackQueryParser.parse("MØ - Final Song")!!
        val mPlain = TrackQueryParser.parse("MO - Final Song")!!
        assertNotEquals(mo.cacheHash, mPlain.cacheHash)
        val moItunesJson = """
            {
              "results": [
                {
                  "artistName": "MØ",
                  "trackName": "Final Song",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/mo/100x100bb.jpg"
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/mo/512x512bb.jpg",
            TrackArtworkMatcher.findItunesArtworkUrl(moItunesJson, mo)
        )

        val eszett = TrackQueryParser.parse("Rammstein - Weißes Fleisch")!!
        val eszettWithout = TrackQueryParser.parse("Rammstein - Weies Fleisch")!!
        assertNotEquals(eszett.cacheHash, eszettWithout.cacheHash)
        val eszettDeezerJson = """
            {
              "data": [
                {
                  "title": "Weißes Fleisch",
                  "artist": { "name": "Rammstein" },
                  "album": {
                    "cover_big": "https://e-cdns-images.dzcdn.net/images/cover/ramm/500x500.jpg"
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/ramm/500x500.jpg",
            TrackArtworkMatcher.findDeezerArtworkUrl(eszettDeezerJson, eszett)
        )
    }

    @Test
    fun stripsFeaturedArtistTagsWhilePreservingNormalParentheticals() {
        val daftPunk = TrackQueryParser.parse("Daft Punk - Get Lucky (feat. Pharrell Williams)")!!
        assertEquals("Get Lucky", daftPunk.title)
        assertEquals("Daft Punk Get Lucky", daftPunk.searchTerm)

        val bracketFt = TrackQueryParser.parse("Artist - Song [ft. Guest]")!!
        assertEquals("Song", bracketFt.title)

        val noDotFeat = TrackQueryParser.parse("Artist - Song (feat Guest)")!!
        assertEquals("Song", noDotFeat.title)

        val normalParenthetical = TrackQueryParser.parse("Artist - Song (Part 2)")!!
        assertEquals("Song (Part 2)", normalParenthetical.title)

        val oliveParenthetical = TrackQueryParser.parse("Artist - Song (Olive Tree)")!!
        assertEquals("Song (Olive Tree)", oliveParenthetical.title)

        val deliveryParenthetical = TrackQueryParser.parse("Artist - Song (Delivery)")!!
        assertEquals("Song (Delivery)", deliveryParenthetical.title)
    }
}
