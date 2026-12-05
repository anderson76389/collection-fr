package eu.kanade.tachiyomi.extension.all.manhuarm

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueParserTest {
    private val base = "https://manhuarmtl.com"

    @Test
    fun currentGridAndLazyImage() {
        val document = Jsoup.parse(
            """<main><div class="mrm-results__grid">
                <article class="mrm-r-item">
                    <a class="mrm-r-item__link" href="/manga/example/">
                        <div class="mrm-r-item__art"><img src="data:image/gif;base64,AA" data-src="/cover.jpg"></div>
                        <h3 class="mrm-r-item__title">Example</h3>
                    </a>
                </article></div><a rel="next" href="?pg=2">Next</a></main>""",
            base,
        )
        assertEquals(
            listOf(CatalogueEntry("$base/manga/example/", "Example", "$base/cover.jpg")),
            CatalogueParser.parse(document, base),
        )
        assertTrue(CatalogueParser.hasNext(document))
    }

    @Test
    fun alternateLayoutDoesNotTreatChaptersOrExternalLinksAsSeries() {
        val document = Jsoup.parse(
            """<main>
                <nav><a href="/manga/menu/"><img src="/menu.jpg" alt="Menu"></a></nav>
                <article><a href="/manga/real/"><img src="/real.jpg" alt="Real series"></a></article>
                <article><a href="/manga/real/chapter-1/"><img src="/chapter.jpg" alt="Chapter"></a></article>
                <article><a href="https://another.example/manga/fake/"><img src="/fake.jpg" alt="Fake"></a></article>
                </main>""",
            base,
        )
        assertEquals(
            listOf(CatalogueEntry("$base/manga/real/", "Real series", "$base/real.jpg")),
            CatalogueParser.parse(document, base),
        )
        assertFalse(CatalogueParser.hasNext(document))
    }

    @Test
    fun separateCoverAndTitleAreMerged() {
        val document = Jsoup.parse(
            """<main><article>
                <a href="/manga/example/"><img src="/cover.jpg"></a>
                <h3><a href="/manga/example/">Example title</a></h3>
                <a href="/manga/example/chapter-1/">Chapter 1</a>
                </article></main>""",
            base,
        )
        assertEquals(
            listOf(CatalogueEntry("$base/manga/example/", "Example title", "$base/cover.jpg")),
            CatalogueParser.parse(document, base),
        )
    }

    @Test
    fun largestAdvertisedCoverWinsOverSmallThumbnail() {
        val document = Jsoup.parse(
            """<picture><source srcset="/cover-160.webp 160w, /cover-900.webp 900w">
                <img data-src="/cover-120.jpg" srcset="/cover-400.jpg 400w" src="/placeholder.gif">
                </picture>""",
            base,
        )
        assertEquals("$base/cover-900.webp", CatalogueParser.bestCover(document.selectFirst("img")))
    }

    @Test
    fun explicitOriginalCoverIsPreferred() {
        val document = Jsoup.parse(
            """<img data-full="/original.jpg" srcset="/small.jpg 120w, /medium.jpg 400w" src="/small.jpg">""",
            base,
        )
        assertEquals("$base/original.jpg", CatalogueParser.bestCover(document.selectFirst("img")))
    }

    @Test
    fun blankPageIsNotAConfirmedEmptySearch() {
        assertFalse(CatalogueParser.isExplicitlyEmpty(Jsoup.parse("<main>Loading...</main>", base)))
        assertTrue(CatalogueParser.isExplicitlyEmpty(Jsoup.parse("<main><p class='no-results'>No results found</p></main>", base)))
    }
}
