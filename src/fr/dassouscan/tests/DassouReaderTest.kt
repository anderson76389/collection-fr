package eu.kanade.tachiyomi.extension.fr.dassouscan

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

class DassouReaderTest {
    private val work = "https://dassouscan.com/manga/example"

    @Test
    fun onlyAUniqueMatchingTitleCanReplaceABrokenLink() {
        val card = """<article class="ap-rel"><a class="ap-rel__title" href="/manga/example">Example</a></article>"""
        val search = Jsoup.parse(card, work)
        assertEquals(work, DassouCatalogue.findExact(search, "example"))
        assertEquals(null, DassouCatalogue.findExact(search, "Exam"))
        assertEquals(null, DassouCatalogue.findExact(Jsoup.parse(card + card.replace("/example", "/other"), work), "Example"))
        assertEquals(false, DassouCatalogue.isWork(search))
        assertEquals(true, DassouCatalogue.isWork(Jsoup.parse("<h1 class=dsc-mf__title>Example</h1>")))
    }

    @Test
    fun keepsFreeRowsAndMarksLockedOnesIndividually() {
        val document = Jsoup.parse(
            """<div class="chapter-row" data-chapter-num="1">
                <a href="/manga/example/chapitre-1"><span class="chapter-title">Chapitre 1</span></a>
                <time datetime="2026-10-16T15:50:06+00:00"></time></div>
                <div data-chapter-num="2"><a class="is-locked" href="/manga/example/chapitre-2">VIP</a></div>
                <a href="/manga/other/chapitre-3">Suggestion</a>""",
            work,
        )
        val rows = DassouCatalogue.chapters(document)
        assertEquals(listOf(2f, 1f), rows.map { it.number })
        assertEquals(listOf(true, false), rows.map { it.locked })
        assertEquals("2026-10-16T15:50:06+00:00", rows.last().timestamp)
    }

    @Test
    fun plainLinksStayWithinOneSeries() {
        val document = Jsoup.parse(
            """<a href="/manga/example/chapitre-5">Lire</a>
                <a href="/manga/other/chapitre-5">Autre</a>""",
            work,
        )
        assertEquals("Chapitre 5", DassouCatalogue.chapters(document).single().name)
    }

    @Test
    fun pagesUseActualImagesAndKeepReadingOrder() {
        val document = Jsoup.parse(
            """<img src="/cover.jpg"><img class="dsc-chapter-strip-img" src="data:image/gif;base64,AAAA" data-src="/a.webp">
                <img class="dsc-chapter-strip-img" data-dsc-offline-url="/b.jpg">
                <img class="dsc-chapter-strip-img" src="/a.webp">""",
            "$work/chapitre-1",
        )
        assertEquals(listOf("https://dassouscan.com/a.webp", "https://dassouscan.com/b.jpg"), DassouCatalogue.pages(document))
    }
}
