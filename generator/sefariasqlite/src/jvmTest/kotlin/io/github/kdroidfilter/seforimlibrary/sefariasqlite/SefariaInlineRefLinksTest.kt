package io.github.kdroidfilter.seforimlibrary.sefariasqlite

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import co.touchlab.kermit.Logger
import io.github.kdroidfilter.seforimlibrary.common.countVisibleChars
import io.github.kdroidfilter.seforimlibrary.core.models.Book
import io.github.kdroidfilter.seforimlibrary.core.models.Category
import io.github.kdroidfilter.seforimlibrary.core.models.Line
import io.github.kdroidfilter.seforimlibrary.dao.repository.SeforimRepository
import io.github.kdroidfilter.seforimlibrary.db.SeforimDb
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sefaria `<a data-ref href="/…">` anchors inside segment text (Otzaria/otzaria#7617):
 * a ref that names one imported line becomes the app's `otzaria://inline-link`; any
 * other ref loses its `<a>` wrapper and keeps its text.
 */
class SefariaInlineRefLinksTest {

    private val tes = "Talmud Eser HaSefirot, Section I, List of Questions on Terminology"

    private fun anchor(ref: String, text: String) =
        "<a data-ref=\"$ref\" href=\"/${ref.replace(' ', '_')}\">$text</a>"

    private fun target(title: String, index: Int, heRef: String?) = SefariaInlineRefLinks.Target(title, index, heRef)

    private fun href(title: String, index: Int, heRef: String) =
        "otzaria://inline-link?path=" + java.net.URLEncoder.encode("$title.txt", Charsets.UTF_8).replace("+", "%20") +
            "&index=" + (index + 1) + "&ref=" + java.net.URLEncoder.encode(heRef, Charsets.UTF_8).replace("+", "%20")

    @Test
    fun resolvedSameBookRefBecomesInlineLink() {
        val content = "<small>(${anchor("$tes 1", "לשאלה")})</small>"
        val out = SefariaInlineRefLinks.rewrite(content) {
            assertEquals("$tes 1", it)
            target("תלמוד עשר הספירות", 615, "תלמוד עשר הספירות, חלק א, לוח השאלות א")
        }
        assertEquals(
            "<small>(<a href=\"${href("תלמוד עשר הספירות", 615, "תלמוד עשר הספירות, חלק א, לוח השאלות א")}\">לשאלה</a>)</small>",
            out,
        )
        assertTrue("index=616&" in out, out)
        assertEquals(countVisibleChars(content), countVisibleChars(out))
    }

    @Test
    fun resolvedOtherBookRefLinksToThatBook() {
        val content = "ראה <a class=\"refLink\" data-ref=\"Bava Kamma 22b:2\" href=\"/Bava_Kamma.22b.2\">בבא קמא כב:</a> שם"
        val out = SefariaInlineRefLinks.rewrite(content) { target("בבא קמא", 140, "בבא קמא כב:") }
        assertEquals("ראה <a href=\"${href("בבא קמא", 140, "בבא קמא כב:")}\">בבא קמא כב:</a> שם", out)
    }

    @Test
    fun unresolvedRefIsStrippedAndKeepsItsText() {
        val content = "עיין <a class=\"refLink\" data-ref=\"Kol Yaakov, Orach Chayim 691:36:1\" " +
            "href=\"/Kol_Yaakov,_Orach_Chayim_691.36.1\">כאן.</a> ע\"ש"
        assertEquals("עיין כאן. ע\"ש", SefariaInlineRefLinks.rewrite(content) { null })
    }

    @Test
    fun hrefOnlyAnchorIsReadFromItsSefariaPath() {
        val anchors = SefariaInlineRefLinks.parse("<a href=\"/Talmud_Eser_HaSefirot,_Section_I,_List_of_Questions_on_Terminology_1\">לשאלה</a>")
        assertEquals(listOf("$tes 1"), anchors.map { it.ref })
        assertEquals("Tosafot on Bava Kamma 22b:2:1", SefariaInlineRefLinks.refFromHref("/Tosafot_on_Bava_Kamma.22b.2.1"))
        assertEquals("Derashat Shabbat HaGadol", SefariaInlineRefLinks.refFromHref("/Derashat_Shabbat_HaGadol"))
        assertNull(SefariaInlineRefLinks.refFromHref("https://he.wikisource.org/w/index.php?oldid=1"))
        assertNull(SefariaInlineRefLinks.refFromHref("//example.org/x"))
        val out = SefariaInlineRefLinks.rewrite("(<a href=\"/Derashat_Shabbat_HaGadol\">לחצו כאן</a>)") {
            assertEquals("Derashat Shabbat HaGadol", it)
            null
        }
        assertEquals("(לחצו כאן)", out)
    }

    @Test
    fun innerMarkupIsKeptWhenLinkedOrStripped() {
        val content = anchor("$tes 2", "<b>לשאלה</b> <small>ב</small>")
        assertEquals("<b>לשאלה</b> <small>ב</small>", SefariaInlineRefLinks.rewrite(content) { null })
        val linked = SefariaInlineRefLinks.rewrite(content) { target("ספר", 0, null) }
        assertEquals("<a href=\"otzaria://inline-link?path=%D7%A1%D7%A4%D7%A8.txt&index=1\"><b>לשאלה</b> <small>ב</small></a>", linked)
    }

    @Test
    fun severalAnchorsInOneLineAreRewrittenEachOnItsOwn() {
        val content = "א ${anchor("$tes 1", "לשאלה")} ב ${anchor("Kol Yaakov 1:1", "כאן")} ג " +
            "<a href=\"https://example.org\">חוץ</a> <a dir=\"rtl\">רגיל</a> ${anchor("$tes 3", "לתשובה")}"
        val out = SefariaInlineRefLinks.rewrite(content) { ref ->
            when (ref) {
                "$tes 1" -> target("תלמוד עשר הספירות", 9, "ט")
                "$tes 3" -> target("תלמוד עשר הספירות", 29, "כט")
                else -> null
            }
        }
        assertEquals(
            "א <a href=\"${href("תלמוד עשר הספירות", 9, "ט")}\">לשאלה</a> ב כאן ג " +
                "<a href=\"https://example.org\">חוץ</a> <a dir=\"rtl\">רגיל</a> " +
                "<a href=\"${href("תלמוד עשר הספירות", 29, "כט")}\">לתשובה</a>",
            out,
        )
        assertEquals(countVisibleChars(content), countVisibleChars(out))
    }

    @Test
    fun linesWithoutSefariaRefAnchorsAreUnchanged() {
        listOf(
            "טקסט רגיל",
            "<a href=\"https://he.wikisource.org/w/index.php?oldid=1055143\">דף ח</a>",
            "<a dir=\"rtl\">x</a>",
            "<a data-ref=\"X 1\" href=\"/X_1\">לא נסגר",
        ).forEach { content ->
            assertEquals(content, SefariaInlineRefLinks.rewrite(content) { error("no anchor expected in $content") })
        }
    }

    @Test
    fun refsResolveToOneLineOrNothing() {
        val entries = listOf(
            RefEntry("$tes 1", "א", "tes", 1),
            RefEntry("$tes 2", "ב", "tes", 2),
            RefEntry("Tosafot on Bava Kamma 22b:1:1", "תוס' א", "tos", 1),
            RefEntry("Tosafot on Bava Kamma 22b:2:1", "תוס' ב", "tos", 2),
            RefEntry("Tosafot on Bava Kamma 22b:2:2", "תוס' ב ב", "tos", 3),
            RefEntry("Shared 1:1", "משותף", "one", 1),
            RefEntry("Shared 1:1", "משותף", "two", 1),
            RefEntry("Split 1:1", "א", "first", 1),
            RefEntry("Split 1:2", "ב", "second", 1),
        )
        val ids = entries.associateWith { (it.path.hashCode().toLong() shl 8) + it.lineIndex }
        val targets = resolveInlineRefTargets(
            refs = listOf("$tes 2", "Tosafot on Bava Kamma 22b:2", "$tes 1-2", "Shared 1:1", "Split 1", "Kol Yaakov 1:1"),
            refsByCanonical = entries.groupBy { canonicalCitation(it.ref) },
            allRefs = entries,
            lineIdOf = { ids[it] },
        )
        assertEquals(ids[entries[1]], targets["$tes 2"])
        assertEquals(ids[entries[3]], targets["Tosafot on Bava Kamma 22b:2"], "a section ref opens its first line")
        assertEquals(ids[entries[0]], targets["$tes 1-2"], "a range opens its first line")
        assertNull(targets["Shared 1:1"], "a ref of two books is ambiguous")
        assertNull(targets["Split 1"], "a section spread over two books is ambiguous")
        assertTrue("Kol Yaakov 1:1" in targets)
        assertNull(targets["Kol Yaakov 1:1"])
    }

    @Test
    fun refUnderATitleVariantResolvesThroughItsPrimaryTitle() {
        // Kaf HaChayim cites "Kol Yaakov, Orach Chayim 691:36:1"; the book is imported as
        // "Kol Yaakov on Shulchan Arukh", whose schema lists "Kol Yaakov" as a titleVariant.
        val entries = listOf(
            RefEntry("Kol Yaakov on Shulchan Arukh, Orach Chayim,  691:36:1", "קול יעקב, תרצא, לו, א", "ky", 10),
            RefEntry("Kol Yaakov on Shulchan Arukh, Yoreh De'ah,  270:1:1", "קול יעקב, רע, א, א", "ky", 20),
            RefEntry("Kol Yaakov on Shulchan Arukh, Yoreh De'ah,  270:5:1", "קול יעקב, רע, ה, א", "ky", 30),
            RefEntry("Other Book 1:1", "אחר", "other", 1),
            RefEntry("Other Book 2:1", "אחר ב", "other", 2),
        )
        val ids = entries.associateWith { (it.path.hashCode().toLong() shl 8) + it.lineIndex }
        val targets = resolveInlineRefTargets(
            refs = listOf(
                "Kol Yaakov, Orach Chayim 691:36:1", "Kol Yaakov, Yoreh De'ah 270:5", "Kol Yaakov, Orach Chayim 1:1",
                "Shared Alias 1:1", "Other 2:1",
            ),
            refsByCanonical = entries.groupBy { canonicalCitation(it.ref) },
            allRefs = entries,
            lineIdOf = { ids[it] },
            titleAliases = mapOf(
                "kol yaakov" to "kol yaakov on shulchan arukh",
                "other" to "other book",
            ),
        )
        assertEquals(ids[entries[0]], targets["Kol Yaakov, Orach Chayim 691:36:1"])
        assertEquals(ids[entries[2]], targets["Kol Yaakov, Yoreh De'ah 270:5"], "a section under an alias opens its first line")
        assertNull(targets["Kol Yaakov, Orach Chayim 1:1"], "the alias does not invent a line the book lacks")
        assertNull(targets["Shared Alias 1:1"])
        assertEquals(ids[entries[4]], targets["Other 2:1"])
    }

    @Test
    fun titleAliasesKeepOnlyVariantsOfOneBook() {
        val aliases = inlineRefTitleAliases(
            listOf(
                "Kol Yaakov on Shulchan Arukh" to listOf("kol yaakov", "kol yaakov on shulchan arukh", "קול יעקב"),
                "Rashi on Genesis" to listOf("rashi", "rashi on bereshit"),
                "Rashi on Exodus" to listOf("rashi", "rashi on shemot"),
            ),
        )
        assertEquals("kol yaakov on shulchan arukh", aliases["kol yaakov"])
        assertEquals("rashi on genesis", aliases["rashi on bereshit"])
        assertNull(aliases["rashi"], "a variant two books share is no alias")
        assertNull(aliases["kol yaakov on shulchan arukh"], "the primary title is not its own alias")
        assertNull(aliases["קול יעקב"], "English refs only")
    }

    @Test
    fun applyWritesTheShippedTitleAndIndexAndStripsTheRest() = runBlocking {
        val dir = Files.createTempDirectory("inline-ref-links")
        val db = dir.resolve("t.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${db.toAbsolutePath()}")
        SeforimDb.Schema.create(driver)
        val repo = SeforimRepository(db.toString(), driver)
        val sourceId = repo.insertSource("Sefaria-Test")
        val catId = repo.insertCategory(Category(0, null, "קבלה", level = 0, order = 1))
        fun book(id: Long, title: String) = Book(
            id = id, categoryId = catId, sourceId = sourceId, title = title, heRef = title,
            authors = emptyList(), pubPlaces = emptyList(), pubDates = emptyList(),
            heShortDesc = null, notesContent = null, order = id.toFloat(), topics = emptyList(),
            isBaseBook = false, totalLines = 3, hasAltStructures = false, hasTeamim = false, hasNekudot = false,
        )
        repo.insertBook(book(1, "תלמוד עשר הספירות"))
        repo.insertBook(book(2, "ספר/עם לוכסן"))
        repo.insertBook(book(3, "ספר אחר"))
        val source = "(${anchor("$tes 1", "לשאלה")}) ${anchor("Other 1", "שם")} ${anchor("Slash 1", "לוכסן")} " +
            anchor("Gone 1", "חסר") + " " + anchor("Kol Yaakov 1", "כאן")
        repo.insertLinesBatch(
            listOf(
                Line(id = 10, bookId = 1, lineIndex = 0, content = source, heRef = "ת\"ע א"),
                Line(id = 11, bookId = 1, lineIndex = 1, content = "שאלה", heRef = "ת\"ע, שאלה א"),
                Line(id = 20, bookId = 2, lineIndex = 0, content = "x", heRef = "לוכסן א"),
                Line(id = 30, bookId = 3, lineIndex = 4, content = "y", heRef = "אחר ה"),
            ),
        )
        repo.close()
        val lines = listOf(
            InlineRefLinkLine(
                bookId = 1, lineId = 10,
                targets = mapOf("$tes 1" to 11L, "Other 1" to 11L, "Slash 1" to 20L, "Gone 1" to 99L, "Kol Yaakov 1" to null),
            ),
        )
        DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}").use { conn ->
            // A later step moved the target line to another book and index (the Peri Megadim split does this).
            conn.createStatement().use { it.executeUpdate("UPDATE line SET bookId = 3, lineIndex = 7 WHERE id = 11") }
            val stats = applyInlineRefLinks(conn, lines, Logger.withTag("test"))
            assertEquals(mapOf(1L to 2), stats.linkedByBook)
            assertEquals(mapOf(1L to 3), stats.strippedByBook)
            assertEquals(listOf("Slash 1", "Gone 1", "Kol Yaakov 1"), stats.strippedRefs.map { it.second })
            val stored = conn.prepareStatement("SELECT content, charCount FROM line WHERE id = 10").use { st ->
                st.executeQuery().use { rs -> rs.next(); rs.getString(1) }
            }
            val link = href("ספר אחר", 7, "ת\"ע, שאלה א")
            assertEquals("(<a href=\"$link\">לשאלה</a>) <a href=\"$link\">שם</a> לוכסן חסר כאן", stored)
            assertEquals(countVisibleChars(source), countVisibleChars(stored))
            // Lines that were not listed are untouched.
            val other = conn.prepareStatement("SELECT content FROM line WHERE id = 20").use { st ->
                st.executeQuery().use { rs -> rs.next(); rs.getString(1) }
            }
            assertEquals("x", other)
        }
        dir.toFile().deleteRecursively()
        Unit
    }

    @Test
    fun versionTextsOfALineAreRewrittenLikeTheLineItself() = runBlocking {
        // Sefaria editions are stored per line in version_line; an edition equal to the line
        // is later stored as NULL (inherit). Its anchors must change the same way, or the
        // edition keeps the dead link and stops inheriting the line.
        val dir = Files.createTempDirectory("inline-ref-versions")
        val db = dir.resolve("t.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${db.toAbsolutePath()}")
        SeforimDb.Schema.create(driver)
        val repo = SeforimRepository(db.toString(), driver)
        val sourceId = repo.insertSource("Sefaria-Test")
        val catId = repo.insertCategory(Category(0, null, "הלכה", level = 0, order = 1))
        fun book(id: Long, title: String) = Book(
            id = id, categoryId = catId, sourceId = sourceId, title = title, heRef = title,
            authors = emptyList(), pubPlaces = emptyList(), pubDates = emptyList(),
            heShortDesc = null, notesContent = null, order = id.toFloat(), topics = emptyList(),
            isBaseBook = false, totalLines = 2, hasAltStructures = false, hasTeamim = false, hasNekudot = false,
        )
        repo.insertBook(book(1, "כף החיים"))
        repo.insertBook(book(2, "קול יעקב"))
        val ky = "Kol Yaakov, Orach Chayim 691:36:1"
        val lineText = "ע\"ש ${anchor(ky, "כאן.")}"
        val onlyInEdition = "לחץ ${anchor("Kol Yaakov, Orach Chayim 690:1:1", "כאן.")} ${anchor("Kol Yaakov, Orach Chayim 282:1:1", "שם")}"
        repo.insertLinesBatch(
            listOf(
                Line(id = 10, bookId = 1, lineIndex = 0, content = lineText, heRef = "כף החיים א"),
                Line(id = 11, bookId = 1, lineIndex = 1, content = "נוסח אחר", heRef = "כף החיים ב"),
                Line(id = 20, bookId = 2, lineIndex = 3, content = "x", heRef = "קול יעקב, תרצא, לו, א"),
                Line(id = 21, bookId = 2, lineIndex = 0, content = "y", heRef = "קול יעקב, תרצ, א, א"),
            ),
        )
        repo.close()
        DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}").use { conn ->
            conn.createStatement().use {
                it.executeUpdate("INSERT INTO book_version(id, bookId, versionTitle, hasContent) VALUES (7, 1, 'Kol Yaakov References', 1)")
            }
            conn.prepareStatement("INSERT INTO version_line(versionId, lineId, content, charCount) VALUES (7, ?, ?, 0)").use { st ->
                for ((lineId, text) in listOf(10L to lineText, 11L to onlyInEdition)) {
                    st.setLong(1, lineId); st.setString(2, text); st.executeUpdate()
                }
            }
            val stats = applyInlineRefLinks(
                conn,
                listOf(
                    InlineRefLinkLine(bookId = 1, lineId = 10, targets = mapOf(ky to 20L)),
                    InlineRefLinkLine(bookId = 1, lineId = 10, targets = mapOf(ky to 20L), versionId = 7),
                    InlineRefLinkLine(
                        bookId = 1, lineId = 11, versionId = 7,
                        targets = mapOf("Kol Yaakov, Orach Chayim 690:1:1" to 21L, "Kol Yaakov, Orach Chayim 282:1:1" to null),
                    ),
                ),
                Logger.withTag("test"),
            )
            fun one(sql: String): String = conn.prepareStatement(sql).use { st ->
                st.executeQuery().use { rs -> rs.next(); rs.getString(1) }
            }
            val line = one("SELECT content FROM line WHERE id = 10")
            assertEquals("ע\"ש <a href=\"${href("קול יעקב", 3, "קול יעקב, תרצא, לו, א")}\">כאן.</a>", line)
            assertEquals(line, one("SELECT content FROM version_line WHERE versionId = 7 AND lineId = 10"), "the edition still equals its line")
            assertEquals(
                "לחץ <a href=\"${href("קול יעקב", 0, "קול יעקב, תרצ, א, א")}\">כאן.</a> שם",
                one("SELECT content FROM version_line WHERE versionId = 7 AND lineId = 11"),
            )
            assertEquals("נוסח אחר", one("SELECT content FROM line WHERE id = 11"))
            // Book counts describe the lines; edition rows are counted on their own.
            assertEquals(mapOf(1L to 1), stats.linkedByBook)
            assertEquals(emptyMap(), stats.strippedByBook)
            assertEquals(2, stats.versionLinked)
            assertEquals(1, stats.versionStripped)
        }
        dir.toFile().deleteRecursively()
        Unit
    }
}
