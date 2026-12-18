package eu.kanade.tachiyomi.extension.fr.solarisscans

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SolarisCatalogueTest {
    private val host = "solaris-scans.fr"
    private val base = "https://$host/manga/"

    @Test
    fun currentCardsKeepOnlyTheHeadingAsTitle() {
        val document = Jsoup.parse(
            """<main><article class="sd-work">
                <a class="sd-work__link" href="/manga/example/">
                    <h3>Example</h3><span>294 chapitres</span><p>Synopsis</p>
                </a>
            </article></main>""",
            base,
        )
        assertEquals("Example", SolarisCatalogue.parse(document, host, "").single().title)
    }

    @Test
    fun ignoresStartButtonAndOrdersChapterNumbersNumerically() {
        val document = Jsoup.parse(
            """<a class="sw-button" href="chapitre-1/">Commencer la lecture</a>
                <a href="chapitre-10/">Chapitre 10</a>
                <a href="chapitre-2/">Chapitre 2</a>
                <a href="chapitre-2-5/">Chapitre 2.5</a>
                <a href="chapitre-1/">Chapitre 1</a>""",
            base,
        )
        val numbers = SolarisCatalogue.chapterLinks(document).map {
            SolarisCatalogue.chapterNumber(it.attr("href").removePrefix("chapitre-").trimEnd('/'))!!
        }
        assertEquals(listOf(10f, 2.5f, 2f, 1f), numbers.sortedDescending())
    }

    @Test
    fun sortsCachedAndLiveRowsWithoutIncludingTheHeroOrSidebar() {
        val doc = Jsoup.parse(
            """<a href="chapitre-1/">Lire</a>
                <aside><a href="chapitre-700/">Autre série</a></aside>
                <div data-chapter-grid>
                    <a class="sw-chapter__link" href="chapitre-12-vf/">Chapitre 12</a>
                    <a class="sw-chapter__link" href="chapitre-2-5/">Chapitre 2,5</a>
                    <a class="sw-chapter__link" href="chapitre-1/">Chapitre 1</a>
                </div>""",
            base,
        )
        val links = SolarisCatalogue.chapterLinks(doc)
        assertEquals(3, links.size)
        val saved = listOf("chapitre-1" to "Commencer la lecture") + links.map { it.attr("href") to it.text() }
        val ordered = SolarisCatalogue.newestFirst(saved, { it.second }, { it.first }, { Float.NaN })
        assertEquals(listOf("chapitre-12-vf/", "chapitre-2-5/", "chapitre-1"), ordered.map { it.first })
    }

    @Test
    fun keepsServerResultsMatchedByAlternativeTitle() {
        val doc = Jsoup.parse(
            """<main class="discover">
                <article class="solaris-catalog-card">
                    <a class="solaris-catalog-card__cover" href="/manga/example/"><img src="/cover.jpg"></a>
                    <h2><a href="/manga/example/">Titre français</a></h2>
                </article>
                <aside><article class="solaris-catalog-card"><h2><a href="/manga/suggestion/">Suggestion</a></h2></article></aside>
                <a href="?catalog_q=example&amp;catalog_page=2">Suivant</a>
                </main>""",
            base,
        )
        val matches = SolarisCatalogue.parse(doc, host, "English alias")
        assertEquals(listOf("Titre français"), matches.map { it.title })
        assertEquals("https://$host/cover.jpg", matches.single().cover?.absUrl("src"))
        assertTrue(SolarisCatalogue.hasNextPage(doc, host, 1))
        assertFalse(SolarisCatalogue.hasNextPage(doc, host, 2))
    }

    @Test
    fun fallbackDoesNotReturnUnrelatedLinks() {
        val doc = Jsoup.parse(
            """<main>
                <a href="/manga/epee/">Épée du nord</a>
                <a href="/manga/epee/">Épée du nord</a>
                <a href="/manga/autre/">Autre titre</a>
                <a href="https://else.example/manga/epee/">Épée du nord</a>
                </main>""",
            base,
        )
        assertEquals(listOf("Épée du nord"), SolarisCatalogue.parse(doc, host, "epee nord").map { it.title })
        assertTrue(SolarisCatalogue.parse(doc, host, "absent").isEmpty())
    }
}
