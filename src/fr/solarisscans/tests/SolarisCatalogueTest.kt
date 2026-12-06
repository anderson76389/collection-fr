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
