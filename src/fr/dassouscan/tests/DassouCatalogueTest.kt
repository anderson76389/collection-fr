package eu.kanade.tachiyomi.extension.fr.dassouscan

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

class DassouCatalogueTest {
    @Test
    fun parsesBothLayoutsAndSkipsMissingTitlesAndChapterLinks() {
        val page = Jsoup.parse(
            """<article class="ap-rel ap-rel--banner">
                <a class="ap-rel__cover"><img src="/cover.webp"></a>
                <a class="ap-rel__title" href="/manga/amber-sword">Amber Sword</a>
                <a class="ap-ch" href="/manga/amber-sword/chapitre-1">Chapitre 1</a>
                </article><article class="ap-rel"></article>
                <article class="dsc-cat-card" data-title="Old"><a class="dsc-cat-card__cover-link" href="/manga/old"></a></article>""",
            "https://dassouscan.com/catalogue",
        )
        val list = DassouCatalogue.entries(page)
        assertEquals(listOf("Amber Sword", "Old"), list.map { it.title })
        assertEquals("https://dassouscan.com/manga/amber-sword", list.first().url)
        assertEquals("https://dassouscan.com/cover.webp", list.first().cover)
    }
}
