package io.github.kdroidfilter.seforimlibrary.sefariasqlite

import co.touchlab.kermit.Logger
import java.net.URLDecoder
import java.net.URLEncoder
import java.sql.Connection

/**
 * Sefaria cross-references embedded in segment text (Otzaria/otzaria#7617).
 *
 * A handful of Sefaria texts carry in-text references to another segment as
 * `<a data-ref="Talmud Eser HaSefirot, Section I, … 1" href="/Talmud_Eser_HaSefirot,_Section_I,_…_1">לשאלה</a>`
 * (some with `class="refLink"`, some with an href only). The `href` is a path on
 * Sefaria's web site, which the app cannot follow, so the word showed as a dead link.
 *
 * Each such anchor becomes either
 *  - an `otzaria://inline-link?path=<title>.txt&index=<line + 1>&ref=<heRef>` link —
 *    the in-text link form the app already follows and the library already ships —
 *    when its ref resolves to exactly one imported line, or
 *  - its bare inner text (the `<a>` wrapper removed, inner markup kept) when it
 *    does not resolve, or resolves to lines of more than one book.
 *
 * Only the anchor tags change: the visible text, and therefore every char offset
 * and the line ids (keyed on the source segment), stay as they were. Other anchors
 * (an absolute `https://` href, a bare `<a dir="rtl">`) are left untouched.
 *
 * Resolution runs in the importer, where Sefaria refs map to lines
 * ([resolveInlineRefTargets]); the rewrite runs after the Peri Megadim split
 * ([applyInlineRefLinks]), so the title and line index written into the link are
 * the ones the shipped book has.
 */
internal object SefariaInlineRefLinks {

    /** One `<a …>…</a>` whose target is a Sefaria ref; offsets index the line content. */
    data class Anchor(
        /** Start of `<a`. */
        val start: Int,
        /** Index just after the opening tag's `>`. */
        val openEnd: Int,
        /** Start of the matching `</a>`. */
        val closeStart: Int,
        /** Sefaria ref: `data-ref`, or the ref decoded from a site-relative `href`. */
        val ref: String,
    ) {
        val end: Int get() = closeStart + CLOSE_TAG.length
    }

    /** Where a resolved ref points in the shipped DB. */
    data class Target(val title: String, val lineIndex: Int, val heRef: String?)

    private const val CLOSE_TAG = "</a>"
    private val OPEN_TAG = Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val DATA_REF_ATTR = Regex("""\bdata-ref\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val HREF_ATTR = Regex("""\bhref\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)

    // A URL address tail ".22b.2.1" (Sefaria writes the space before the address as '.').
    private val URL_ADDRESS_TAIL = Regex("""\.((?:\d+[ab]?)(?:\.\d+[ab]?)*)$""")

    /** Cheap pre-filter for the import loop. */
    fun mayContainAnchor(content: String): Boolean =
        content.contains("<a ", ignoreCase = true) && (content.contains("data-ref") || content.contains("href=\"/"))

    /**
     * Sefaria-ref anchors of [content], in order. An anchor needs a `data-ref`, or an
     * `href` that is a site-relative Sefaria path ("/Title,_Section_1"); anchors with
     * neither, or without a closing `</a>`, are not Sefaria refs and are skipped.
     */
    fun parse(content: String): List<Anchor> {
        if (!mayContainAnchor(content)) return emptyList()
        val result = mutableListOf<Anchor>()
        var from = 0
        while (true) {
            val open = OPEN_TAG.find(content, from) ?: break
            val tag = open.value
            val ref = DATA_REF_ATTR.find(tag)?.groupValues?.get(1)?.let(::decodeEntities)?.trim()?.takeIf { it.isNotEmpty() }
                ?: HREF_ATTR.find(tag)?.groupValues?.get(1)?.let(::refFromHref)
            val openEnd = open.range.last + 1
            val close = content.indexOf(CLOSE_TAG, openEnd, ignoreCase = true)
            if (ref == null || close < 0) {
                from = openEnd
                continue
            }
            // A nested opening tag would make the first </a> belong to it.
            val nested = OPEN_TAG.find(content, openEnd)
            if (nested != null && nested.range.first < close) {
                from = openEnd
                continue
            }
            result += Anchor(open.range.first, openEnd, close, ref)
            from = close + CLOSE_TAG.length
        }
        return result
    }

    /**
     * The ref of a site-relative Sefaria href, or null for any other href.
     * "/Talmud_Eser_HaSefirot,_Section_I,_List_1" → "Talmud Eser HaSefirot, Section I, List 1";
     * "/Tosafot_on_Bava_Kamma.22b.2.1" → "Tosafot on Bava Kamma 22b:2:1".
     */
    fun refFromHref(href: String): String? {
        val raw = decodeEntities(href.trim())
        if (!raw.startsWith("/") || raw.startsWith("//")) return null
        val path = raw.substring(1).substringBefore('?').substringBefore('#')
        if (path.isEmpty()) return null
        val decoded = runCatching { URLDecoder.decode(path.replace("+", "%2B"), Charsets.UTF_8) }.getOrNull() ?: return null
        val spaced = decoded.replace('_', ' ').trim()
        val tail = URL_ADDRESS_TAIL.find(spaced)
        val ref = if (tail != null && tail.range.first > 0) {
            spaced.substring(0, tail.range.first) + " " + tail.groupValues[1].replace('.', ':')
        } else {
            spaced
        }
        return ref.takeIf { it.isNotBlank() }
    }

    private fun decodeEntities(s: String): String =
        if (!s.contains('&')) s else s.replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")

    /**
     * [content] with every Sefaria-ref anchor rewritten: [targetOf] gives the link
     * target of an anchor's ref, or null to strip the anchor and keep its inner text.
     */
    fun rewrite(content: String, targetOf: (String) -> Target?): String {
        val anchors = parse(content)
        if (anchors.isEmpty()) return content
        val sb = StringBuilder(content.length)
        var pos = 0
        for (anchor in anchors) {
            sb.append(content, pos, anchor.start)
            val target = targetOf(anchor.ref)
            val inner = content.substring(anchor.openEnd, anchor.closeStart)
            if (target == null) {
                sb.append(inner)
            } else {
                sb.append("<a href=\"").append(inlineLinkHref(target)).append("\">").append(inner).append(CLOSE_TAG)
            }
            pos = anchor.end
        }
        sb.append(content, pos, content.length)
        return sb.toString()
    }

    /**
     * The app's in-text link (HtmlLinkHandler, `otzaria://inline-link`): `path` is the
     * book's file name (the app keeps the part after the last '/' and drops ".txt"),
     * `index` is 1-based, `ref` is shown when the book opens. Same shape as the links
     * the library already ships in Otzaria books.
     */
    fun inlineLinkHref(target: Target): String = buildString {
        append("otzaria://inline-link?path=").append(encode(target.title + ".txt"))
        append("&index=").append(target.lineIndex + 1)
        target.heRef?.takeIf { it.isNotBlank() }?.let { append("&ref=").append(encode(it)) }
    }

    /** A title the app's path handling would cut ('/' or '\' inside it) cannot be linked by title. */
    fun linkableTitle(title: String): Boolean = title.isNotBlank() && '/' !in title && '\\' !in title

    private fun encode(s: String): String = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")
}

/**
 * One imported text carrying Sefaria-ref anchors: a line, or — with [versionId] — one
 * Sefaria edition of that line (`version_line`), and each anchor's resolved target line
 * (null = strip).
 */
internal data class InlineRefLinkLine(
    val bookId: Long,
    val lineId: Long,
    val targets: Map<String, Long?>,
    val versionId: Long? = null,
)

/**
 * Resolves Sefaria refs to line ids. A ref (or the start of a range) resolves when its
 * canonical form names exactly one imported line, or — for a section ref ("22b:2") —
 * when the lines under it all belong to one book; it then points at the section's first
 * line. A ref found in more than one book, or nowhere, resolves to null.
 *
 * A ref that does not resolve under its own title is retried with a leading
 * [titleAliases] key (canonical titleVariant → canonical primary title, see
 * [inlineRefTitleAliases]) replaced by the book's primary title, as the alt-TOC
 * builder does: Kaf HaChayim cites "Kol Yaakov, Orach Chayim 691:36:1", a book
 * imported as "Kol Yaakov on Shulchan Arukh".
 */
internal fun resolveInlineRefTargets(
    refs: Collection<String>,
    refsByCanonical: Map<String, List<RefEntry>>,
    allRefs: List<RefEntry>,
    lineIdOf: (RefEntry) -> Long?,
    titleAliases: Map<String, String> = emptyMap(),
): Map<String, Long?> {
    if (refs.isEmpty()) return emptyMap()
    val aliasesLongestFirst = titleAliases.keys.sortedByDescending { it.length }
    fun viaAlias(canonical: String): String? {
        for (alias in aliasesLongestFirst) {
            if (canonical.startsWith("$alias ")) return titleAliases.getValue(alias) + canonical.substring(alias.length)
        }
        return null
    }
    // Candidate canonical forms per ref, in the order they are tried.
    val candidatesOf = refs.associateWith { ref ->
        val canonical = parseCitationRange(canonicalCitation(ref))?.startCanonical ?: canonicalCitation(ref)
        listOfNotNull(canonical, viaAlias(canonical)?.let { parseCitationRange(it)?.startCanonical ?: it })
    }
    // Section refs: the first line under the prefix, per book.
    val sectionWanted = candidatesOf.values.flatten().filterTo(HashSet()) { refsByCanonical[it].isNullOrEmpty() }
    val firstByPath = HashMap<String, HashMap<String, RefEntry>>()
    if (sectionWanted.isNotEmpty()) {
        for (entry in allRefs) {
            for (prefix in addressPrefixes(canonicalCitation(entry.ref))) {
                if (prefix !in sectionWanted) continue
                val byPath = firstByPath.getOrPut(prefix) { HashMap() }
                val current = byPath[entry.path]
                if (current == null || entry.lineIndex < current.lineIndex) byPath[entry.path] = entry
            }
        }
    }
    val result = HashMap<String, Long?>()
    for ((ref, candidates) in candidatesOf) {
        var target: Long? = null
        for (candidate in candidates) {
            val exact = refsByCanonical[candidate].orEmpty().distinctBy { it.path to it.lineIndex }
            val sections = firstByPath[candidate]?.values.orEmpty()
            // One line, or one book's section: resolved. More than one: ambiguous, stop here.
            val single = when {
                exact.size == 1 -> exact.single()
                exact.size > 1 -> break
                sections.size == 1 -> sections.single()
                sections.size > 1 -> break
                else -> null
            } ?: continue
            target = lineIdOf(single)
            break
        }
        result[ref] = target
    }
    return result
}

/**
 * Canonical English titleVariant → canonical primary title, from each imported book's
 * (primary title, alias keys). A variant listed by two books, or equal to a primary
 * title, is left out: it cannot name one book.
 */
internal fun inlineRefTitleAliases(books: List<Pair<String, List<String>>>): Map<String, String> {
    val primaries = books.mapTo(HashSet()) { canonicalCitation(it.first) }
    val result = HashMap<String, String>()
    val shared = HashSet<String>()
    for ((title, aliasKeys) in books) {
        val primary = canonicalCitation(title)
        for (key in aliasKeys) {
            val alias = canonicalCitation(key)
            if (alias.isBlank() || alias in primaries || alias.any { it in '\u0590'..'\u05FF' }) continue
            val previous = result.putIfAbsent(alias, primary)
            if (previous != null && previous != primary) shared += alias
        }
    }
    result.keys.removeAll(shared)
    return result
}

/** Counts of one [applyInlineRefLinks] run, per source book. */
internal data class InlineRefLinkStats(
    val linkedByBook: Map<Long, Int>,
    val strippedByBook: Map<Long, Int>,
    val strippedRefs: List<Pair<Long, String>>,
    /** Anchors in edition texts (`version_line`), counted apart from the lines. */
    val versionLinked: Int = 0,
    val versionStripped: Int = 0,
)

/**
 * Rewrites the anchors of [lines] in the DB behind [conn] — line texts, and edition texts
 * (`version_line`) for entries with a version id, so an edition equal to its line stays equal. Run after every step that
 * moves lines between books or renumbers them, so the link carries the shipped title
 * and line index. A ref whose target line is gone, or whose book title cannot be
 * carried by the link, is stripped like an unresolved one.
 */
internal fun applyInlineRefLinks(conn: Connection, lines: List<InlineRefLinkLine>, logger: Logger): InlineRefLinkStats {
    val linked = HashMap<Long, Int>()
    val stripped = HashMap<Long, Int>()
    val strippedRefs = mutableListOf<Pair<Long, String>>()
    var versionLinked = 0
    var versionStripped = 0
    if (lines.isEmpty()) return InlineRefLinkStats(linked, stripped, strippedRefs)
    val targetCache = HashMap<Long, SefariaInlineRefLinks.Target?>()
    fun target(lineId: Long): SefariaInlineRefLinks.Target? = targetCache.getOrPut(lineId) {
        conn.prepareStatement(
            "SELECT b.title, l.lineIndex, l.heRef FROM line l JOIN book b ON b.id = l.bookId WHERE l.id = ?",
        ).use { st ->
            st.setLong(1, lineId)
            st.executeQuery().use { rs ->
                if (!rs.next()) null
                else SefariaInlineRefLinks.Target(rs.getString(1), rs.getInt(2), rs.getString(3))
                    .takeIf { SefariaInlineRefLinks.linkableTitle(it.title) }
            }
        }
    }
    val autoCommit = conn.autoCommit
    conn.autoCommit = false
    try {
        val selectLine = conn.prepareStatement("SELECT bookId, content FROM line WHERE id = ?")
        val updateLine = conn.prepareStatement("UPDATE line SET content = ? WHERE id = ?")
        val selectVersion = conn.prepareStatement("SELECT content FROM version_line WHERE versionId = ? AND lineId = ?")
        val updateVersion = conn.prepareStatement("UPDATE version_line SET content = ? WHERE versionId = ? AND lineId = ?")
        try {
            for (line in lines) {
                val versionId = line.versionId
                val (bookId, content) = if (versionId == null) {
                    selectLine.setLong(1, line.lineId)
                    selectLine.executeQuery().use { rs ->
                        check(rs.next()) { "Inline Sefaria ref line ${line.lineId} is missing" }
                        rs.getLong(1) to rs.getString(2)
                    }
                } else {
                    selectVersion.setLong(1, versionId)
                    selectVersion.setLong(2, line.lineId)
                    // A row the versions batch did not keep has nothing to rewrite.
                    line.bookId to (selectVersion.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null } ?: continue)
                }
                val rewritten = SefariaInlineRefLinks.rewrite(content) { ref ->
                    check(ref in line.targets) { "Inline Sefaria ref '$ref' of line ${line.lineId} was not resolved" }
                    val resolved = line.targets[ref]?.let(::target)
                    when {
                        versionId != null && resolved == null -> {
                            versionStripped++
                            strippedRefs += line.lineId to ref
                        }
                        versionId != null -> versionLinked++
                        resolved == null -> {
                            stripped.merge(bookId, 1, Int::plus)
                            strippedRefs += line.lineId to ref
                        }
                        else -> linked.merge(bookId, 1, Int::plus)
                    }
                    resolved
                }
                if (rewritten == content) continue
                if (versionId == null) {
                    updateLine.setString(1, rewritten)
                    updateLine.setLong(2, line.lineId)
                    updateLine.executeUpdate()
                } else {
                    updateVersion.setString(1, rewritten)
                    updateVersion.setLong(2, versionId)
                    updateVersion.setLong(3, line.lineId)
                    updateVersion.executeUpdate()
                }
            }
        } finally {
            listOf(selectLine, updateLine, selectVersion, updateVersion).forEach { it.close() }
        }
        conn.commit()
    } catch (e: Throwable) {
        conn.rollback()
        throw e
    } finally {
        conn.autoCommit = autoCommit
    }
    val books = (linked.keys + stripped.keys).sorted()
    logger.i {
        "Inline Sefaria ref anchors: ${linked.values.sum()} linked, ${stripped.values.sum()} stripped " +
            "(per book: " + books.joinToString { "$it=${linked[it] ?: 0}/${stripped[it] ?: 0}" } + "); " +
            "editions: $versionLinked linked, $versionStripped stripped"
    }
    strippedRefs.forEach { (lineId, ref) -> logger.i { "Inline Sefaria ref stripped: line $lineId ref '$ref'" } }
    return InlineRefLinkStats(linked, stripped, strippedRefs, versionLinked, versionStripped)
}
