package io.github.kdroidfilter.seforimlibrary.sefariasqlite

import co.touchlab.kermit.Logger
import io.github.kdroidfilter.seforimlibrary.sefariasqlite.manuallinks.legacyHeRefKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Named-node (complex-schema) heRefs used to carry two spaces before the first address
 * ("משנה ברורה,  רמג, א"). The reader now writes one; data keyed by the old spelling
 * must keep resolving without being rewritten.
 */
class HeRefSpacingTest {

    @Test
    fun namedNodeHeRefsHaveSingleSpacesAndEnglishRefsAreUnchanged() {
        val text = Json.parseToJsonElement(
            """
            {
              "Zeraim": [["a1", "a2"]],
              "Mixed": { "Part B": [["b1"]] },
              "": [["d1"]]
            }
            """
        )
        val walk = SefariaBookPayloadReader(Json, Logger.withTag("HeRefSpacingTest"))
            .walkTextWithSchema(schema, text, "ספר", "Book")

        assertEquals(
            listOf("ספר, זרעים, א, א", "ספר, זרעים, א, ב", "ספר, מעורב, חלק ב, א, א", "ספר, א, א"),
            walk.refs.map { it.heRef },
        )
        assertTrue(walk.refs.none { ",  " in it.heRef }, walk.refs.map { it.heRef }.toString())
        // The English ref is the LINKER sidecar / citation key: deliberately untouched.
        assertEquals(
            listOf("Book, Zeraim,  1:1", "Book, Zeraim,  1:2", "Book, Mixed, Part B,  1:1", "Book,  1:1"),
            walk.refs.map { it.ref },
        )
    }

    @Test
    fun manualLinksKeyBothSpellingsTogether() {
        val title = "סידור אשכנז"
        val old = legacyHeRefKey(title, "סידור אשכנז, ימי חול, תפילת שחרית,  א")
        val new = legacyHeRefKey(title, "סידור אשכנז, ימי חול, תפילת שחרית, א")
        assertEquals(new, old)
        assertEquals("סידור אשכנז ימי חול, תפילת שחרית, א", new)
        // The simple-schema spellings of 4e286b9f still meet as before.
        assertEquals(legacyHeRefKey("כתר מלכות", "כתר מלכות, א"), legacyHeRefKey("כתר מלכות", "כתר מלכות א"))
        assertNotEquals(legacyHeRefKey(title, "סידור אשכנז, ימי חול, א"), legacyHeRefKey(title, "סידור אשכנז, ימי חול, ב"))
    }

    @Test
    fun turSeifMarkersApplyToTheSingleSpacedHeRef() {
        val segment = turSnapshot("Tur, Orach Chayim 2")
        // The resource keeps the old spelling of this segment.
        assertTrue(
            "טור, אורח חיים,  ב, א" in SefariaTurSeifMarkers.loadPoints(SefariaTurSeifMarkers::class.java.classLoader),
        )
        val marked = SefariaTurSeifMarkers.apply("טור", "טור, אורח חיים, ב, א", segment, recordStats = false)
        assertNotEquals(segment, marked)
        assertTrue("[סעיף א]" in marked, marked)
        assertEquals(
            SefariaTurSeifMarkers.apply("טור", "טור, אורח חיים,  ב, א", segment, recordStats = false),
            marked,
        )
    }

    @Test
    fun curatedCommentaryLinkWithTheOldSpellingStillResolves() {
        val entries = SefariaCuratedCommentaryLinks.parse(
            sequenceOf("מאירי על חולין,  צו., ג\tחולין, צו., ו\tהמשנה החמישית\tהאוכל מגיד"),
        )
        val refs = listOf(
            RefEntry("Meiri on Chullin,  96a:3", "מאירי על חולין, צו., ג", "meiri", 3),
            RefEntry("Chullin 96a:6", "חולין, צו., ו", "chullin", 7),
        )
        val lineKeyToId = mapOf(("meiri" to 2) to 30L, ("chullin" to 6) to 70L)
        val lineIdToBookId = mapOf(30L to 2L, 70L to 1L)
        val resolved = SefariaCuratedCommentaryLinks.resolve(
            entries, refs, lineKeyToId, lineIdToBookId, Logger.withTag("HeRefSpacingTest"),
        ).single()
        assertEquals(30L, resolved.commentaryLineId)
        assertEquals(2L, resolved.commentaryBookId)
        assertEquals(70L, resolved.baseLineId)
    }

    @Test
    fun linkerContextFromBeforeTheFixIsTheSameLocation() {
        assertTrue(linkerContextMatches("משנה ברורה, רמג, א", "משנה ברורה,  רמג, א"))
        assertTrue(linkerContextMatches("משנה ברורה, רמג, א", "משנה ברורה, רמג, א"))
        assertFalse(linkerContextMatches("משנה ברורה, רמג, א", "משנה ברורה,  רמג, ב"))
    }

    private fun turSnapshot(ref: String): String =
        requireNotNull(javaClass.classLoader.getResourceAsStream("tur_inline_markers.json")).use {
            Json.parseToJsonElement(it.bufferedReader(Charsets.UTF_8).readText())
                .jsonObject.getValue("snapshots").jsonObject.getValue(ref)
                .jsonObject.getValue("text").jsonArray[0].jsonPrimitive.content
        }

    private fun leaf(key: String, title: String, heTitle: String) = """
        {
          "nodeType": "JaggedArrayNode", "depth": 2, "key": "$key",
          "title": "$title", "heTitle": "$heTitle",
          "sectionNames": ["Siman", "Seif"], "heSectionNames": ["סימן", "סעיף"],
          "addressTypes": ["Integer", "Integer"]
        }
    """

    private val schema = Json.parseToJsonElement(
        """
        {
          "key": "Book", "title": "Book", "heTitle": "ספר",
          "nodes": [
            ${leaf("Zeraim", "Zeraim", "זרעים")},
            {
              "key": "Mixed", "title": "Mixed", "heTitle": "מעורב",
              "nodes": [${leaf("Part B", "Part B", "חלק ב")}]
            },
            ${leaf("default", "", "")}
          ]
        }
        """
    ).jsonObject
}
