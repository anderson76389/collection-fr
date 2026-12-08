package eu.kanade.tachiyomi.extension.fr.scanmanga

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScanMangaPublicSearchTest {
    private val base = "https://www.scan-manga.com"

    @Test
    fun directoryFallbackFiltersAndDeduplicatesRealSeries() {
        val doc = Jsoup.parse(
            """<a href="/123-456/Epee-du-nord.html">Épée du Nord</a>
                <a href="/123-456/Epee-du-nord.html">Épée du Nord</a>
                <a href="/456-789/Autre.html">Autre œuvre</a>
                <a href="/lecture-en-ligne/Chapitre_123.html">Épée chapitre</a>
                <a href="https://other.example/123-456/Epee.html">Épée du Nord</a>
                <a href="https://scan-manga.com.other.example/123-456/Epee.html">Épée du Nord</a>
                <a href="https://fakescan-manga.com/123-456/Epee.html">Épée du Nord</a>
                <a href="http://www.scan-manga.com/123-456/Epee.html">Épée du Nord</a>""",
            base,
        )
        val matches = ScanMangaPublicSearch.parse(doc, "epee nord", "scan-manga.com")
        assertEquals(listOf("Épée du Nord"), matches.map { it.title })
        assertEquals("$base/123-456/Epee-du-nord.html", matches.single().url)
    }

    @Test
    fun pageListRequestMustTargetTheExactSiteAndChapter() {
        val endpoint = "https://bqj.scan-manga.com/lel/123.json"
        assertEquals(true, ScanMangaChapterUrls.isReaderEndpoint(endpoint, 123))
        assertEquals(false, ScanMangaChapterUrls.isReaderEndpoint(endpoint, 124))
        assertEquals(false, ScanMangaChapterUrls.isReaderEndpoint("http://bqj.scan-manga.com/lel/123.json", 123))
        assertEquals(false, ScanMangaChapterUrls.isReaderEndpoint("https://bqj.scan-manga.com.example.org/lel/123.json", 123))
        assertEquals(false, ScanMangaChapterUrls.isReaderEndpoint("https://bqj.scan-manga.com:8443/lel/123.json", 123))
        assertEquals(false, ScanMangaChapterUrls.isReaderEndpoint("https://user@bqj.scan-manga.com/lel/123.json", 123))
    }

    @Test
    fun alternateChapterAddressPreservesExactPathQueryAndChapterId() {
        val path = "/lecture-en-ligne/Example_123.html?view=1"
        val desktop = "$base$path"
        val mobile = "https://m.scan-manga.com$path"
        assertEquals(mobile, ScanMangaChapterUrls.alternateChapterUrl(desktop))
        assertEquals(desktop, ScanMangaChapterUrls.alternateChapterUrl(mobile))
        assertEquals(123, ScanMangaChapterUrls.chapterId(mobile))
        assertNull(ScanMangaChapterUrls.alternateChapterUrl("https://reader.scan-manga.com$path"))
        assertNull(ScanMangaChapterUrls.alternateChapterUrl("https://www.scan-manga.com.other.example$path"))
        assertNull(ScanMangaChapterUrls.alternateChapterUrl("http://www.scan-manga.com$path"))
        assertNull(ScanMangaChapterUrls.alternateChapterUrl("https://www.scan-manga.com:8443$path"))
        assertNull(ScanMangaChapterUrls.alternateChapterUrl("$base/123-456/Example.html"))
        assertNull(ScanMangaChapterUrls.alternateChapterUrl("$base/lecture-en-ligne/invalid.html"))
    }

    @Test
    fun chapterAddressesPreserveLegacyIdsAndExplicitHosts() {
        val path = "/lecture-en-ligne/Example_123.html"
        assertEquals(path, ScanMangaChapterUrls.storageUrl(base, "https://m.scan-manga.com$path"))
        assertEquals("$base$path", ScanMangaChapterUrls.resolve(base, path))
        assertEquals("$base$path", ScanMangaChapterUrls.resolve(base, "https://m.scan-manga.com$path"))
        val explicit = "https://reader.scan-manga.com$path"
        assertEquals(explicit, ScanMangaChapterUrls.storageUrl(base, explicit))
        assertEquals(explicit, ScanMangaChapterUrls.resolve(base, explicit))
        val unrelated = "https://m.scan-manga.com.other.example$path"
        assertEquals(unrelated, ScanMangaChapterUrls.storageUrl(base, unrelated))
        assertEquals(unrelated, ScanMangaChapterUrls.resolve(base, unrelated))
        assertEquals(123, ScanMangaChapterUrls.chapterId("$base$path?view=1"))
        assertNull(ScanMangaChapterUrls.chapterId("$base/lecture-en-ligne/invalid.html"))
    }
}
