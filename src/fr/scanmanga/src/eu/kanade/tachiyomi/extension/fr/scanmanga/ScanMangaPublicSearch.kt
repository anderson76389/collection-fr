package eu.kanade.tachiyomi.extension.fr.scanmanga

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import java.text.Normalizer
import java.util.Locale

internal object ScanMangaPublicSearch {
    data class Entry(val title: String, val url: String, val thumbnail: String?)

    private val seriesPath = Regex("""^/\d+(?:-\d+)?/[^/]+\.html$""")

    fun parse(document: Document, query: String, domain: String): List<Entry> {
        val terms = normalize(query).split(' ').filter(String::isNotBlank)
        if (terms.isEmpty()) return emptyList()
        return document.select("a[href]").mapNotNull { link ->
            val url = link.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
            if (url.scheme != "https" || (url.host != domain && !url.host.endsWith(".$domain")) || !seriesPath.matches(url.encodedPath)) return@mapNotNull null
            val image = link.selectFirst("img")
            val title = link.text().ifBlank { link.attr("title") }.ifBlank { image?.attr("alt").orEmpty() }
            if (title.isBlank()) return@mapNotNull null
            val searchable = normalize(title + " " + url.pathSegments.last().removeSuffix(".html"))
            if (!terms.all { it in searchable }) return@mapNotNull null
            Entry(title, url.newBuilder().query(null).fragment(null).build().toString(), ScanMangaCovers.bestCover(image))
        }.distinctBy { it.url }
    }

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
}
