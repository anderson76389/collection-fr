package eu.kanade.tachiyomi.extension.fr.solarisscans

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.text.Normalizer
import java.util.Locale

internal object SolarisCatalogue {
    data class Entry(val title: String, val url: String, val cover: Element?)

    fun chapterLinks(document: Document): List<Element> {
        // Never mix navigation, recommendations or "Commencer" with real rows.
        val rows = document.select("article.sw-chapter a.sw-chapter__link[href], [data-chapter-grid] a.sw-chapter__link[href]")
        if (rows.isNotEmpty() || document.selectFirst("[data-chapter-grid], article.sw-chapter") != null) return rows
        return document.select("a[href]").filterNot {
            it.hasClass("sw-button") || it.text().contains("Commencer la lecture", ignoreCase = true)
        }
    }

    private val labelNumber = Regex("""(?i)\b(?:chapitre|chap|ch)\.?\s*#?\s*(\d+(?:[.,]\d+)?)""")
    private val slugNumber = Regex("""(?i)(?:^|/)chapitre-(\d+(?:[.,-]\d+)?)""")

    fun chapterNumber(value: String) = value.trim().replace('-', '.').replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() }

    fun numberFor(name: String, url: String): Float? {
        val label = labelNumber.find(name)?.groupValues?.get(1)
        val slug = slugNumber.find(url.substringBefore('?').substringBefore('#'))?.groupValues?.get(1)
        return label?.let(::chapterNumber) ?: slug?.let(::chapterNumber)
    }

    fun <T> newestFirst(rows: List<T>, name: (T) -> String, url: (T) -> String, number: (T) -> Float) = rows
        .distinctBy { url(it).substringBefore('#').substringBefore('?').trimEnd('/') }
        .map { row -> row to (numberFor(name(row), url(row)) ?: number(row).takeIf { it.isFinite() && it >= 0 }) }
        .sortedByDescending { it.second }
        .map { it.first }

    fun parse(document: Document, host: String, query: String): List<Entry> {
        val root = document.selectFirst("main") ?: document
        val cards = root.select("article.solaris-catalog-card, article.sd-work")
        val links = if (cards.isNotEmpty()) {
            cards.mapNotNull { it.selectFirst("a.sd-work__link[href], h2 a[href], h3 a[href], a[class*=title][href]") }
        } else {
            root.select("a[href]")
        }

        return links.mapNotNull { link ->
            val href = link.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
            val segments = href.pathSegments.filter(String::isNotBlank)
            if (href.host != host || segments.size != 2 || segments.first() != "manga") return@mapNotNull null
            if (link.closest("aside") != null) return@mapNotNull null

            val card = link.closest("article") ?: link.parent() ?: link
            val title = link.selectFirst("h3")?.text().orEmpty().ifBlank { link.text() }.ifBlank {
                card.selectFirst("h2, h3, h4")?.text().orEmpty()
            }.ifBlank {
                link.attr("title")
            }.ifBlank {
                link.selectFirst("img[alt]")?.attr("alt").orEmpty()
            }
            if (title.isBlank()) return@mapNotNull null
            // A genuine server result can match an alternative title. Filter only
            // the broad fallback selectors, not the real search result cards.
            if (cards.isEmpty() && query.isNotBlank() && !matches(title + " " + segments[1], query)) return@mapNotNull null
            val url = href.newBuilder().query(null).fragment(null).build().toString()
            Entry(title, url, card.selectFirst(".solaris-catalog-card__cover img, img"))
        }.distinctBy { it.url.trimEnd('/') }
    }

    fun hasNextPage(document: Document, host: String, page: Int): Boolean = document.select("a[href]").any {
        val next = it.absUrl("href").toHttpUrlOrNull()
        next?.host == host && next.queryParameter("catalog_page") == (page + 1).toString()
    }

    private fun matches(title: String, query: String): Boolean {
        fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        val normalized = normalize(title)
        return normalize(query).split(' ').filter(String::isNotBlank).all { it in normalized }
    }
}
