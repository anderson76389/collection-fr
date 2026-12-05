package eu.kanade.tachiyomi.extension.fr.scanmanga

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanMangaCoversTest {
    private val base = "https://m.scan-manga.com"
    private val series = "$base/123/Example.html"
    private val thumbnail = "https://static.scan-manga.com/img/manga/small.jpg"

    @Test
    fun detailMetadataBeatsListSize() {
        val doc = Jsoup.parse(
            """<meta itemprop="image" content="https://static.scan-manga.com/img/manga/original.jpg">
                <div class="full_img_serie"><img src="$thumbnail" itemprop="image"></div>""",
            series,
        )
        assertEquals("https://static.scan-manga.com/img/manga/original.jpg", ScanMangaCovers.detail(doc))
    }

    @Test
    fun fullSizeAttributeBeatsThumbnail() {
        val doc = Jsoup.parse(
            """<div class="full_img_serie"><img data-full="/full.jpg" src="$thumbnail"></div>""",
            series,
        )
        assertEquals("$base/full.jpg", ScanMangaCovers.detail(doc))
    }

    @Test
    fun coverReferenceKeepsFallbackAndChangesCacheKey() {
        val url = ScanMangaCovers.reference(series, thumbnail).toHttpUrl()
        assertTrue(ScanMangaCovers.isReference(url))
        assertEquals(thumbnail, ScanMangaCovers.fallback(url))
        assertEquals(series, url.newBuilder().fragment(null).build().toString())
        assertNull(ScanMangaCovers.fallback(ScanMangaCovers.reference(series, "https://other.example/image.jpg").toHttpUrl()))
        assertNull(ScanMangaCovers.fallback(ScanMangaCovers.reference(series, "https://scan-manga.com.other.example/image.jpg").toHttpUrl()))
        assertNull(ScanMangaCovers.fallback(ScanMangaCovers.reference(series, "http://static.scan-manga.com/image.jpg").toHttpUrl()))
    }
}
