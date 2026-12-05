package eu.kanade.tachiyomi.extension.all.manhuarm

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.util.Locale

internal data class CatalogueEntry(val url: String, val title: String, val imageUrl: String?)

internal object CatalogueParser {
    private val mangaPath = Regex("^/manga/[^/]+/?$")
    private val emptyText = Regex(
        """\b(no results|no manga found|nothing found|no posts found|no matches|aucun résultat|aucune œuvre)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun isSiteUrl(url: String, baseUrl: String): Boolean {
        val target = runCatching { URI(url) }.getOrNull() ?: return false
        val base = runCatching { URI(baseUrl) }.getOrNull() ?: return false
        val host = target.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return false
        return target.scheme == "https" && host == base.host?.lowercase(Locale.ROOT)?.removePrefix("www.")
    }

    private fun seriesUrl(link: Element, baseUrl: String): String? {
        val absolute = link.absUrl("href")
        if (!isSiteUrl(absolute, baseUrl)) return null
        val uri = runCatching { URI(absolute) }.getOrNull() ?: return null
        if (!mangaPath.matches(uri.path.orEmpty())) return null
        if (uri.path.substringAfter("/manga/").trimEnd('/') == "page") return null
        return baseUrl.trimEnd('/') + uri.path.trimEnd('/') + "/"
    }

    private fun imageUrl(image: Element?): String? = image?.let {
        sequenceOf("data-src", "data-lazy-src", "data-original", "src")
            .map { attribute -> it.absUrl(attribute) }
            .firstOrNull { url -> url.startsWith("https://") || url.startsWith("http://") }
    }

    private fun entry(link: Element, card: Element, baseUrl: String): CatalogueEntry? {
        val url = seriesUrl(link, baseUrl) ?: return null
        val image = card.selectFirst("img")
        val title = sequenceOf(
            card.selectFirst(".mrm-r-item__title, .post-title, .manga-title, h2, h3, h4")?.text(),
            link.attr("title"),
            link.text(),
            image?.attr("alt"),
        ).filterNotNull().map(String::trim).firstOrNull(String::isNotEmpty) ?: return null
        return CatalogueEntry(url, title, imageUrl(image))
    }

    fun parse(document: Document, baseUrl: String): List<CatalogueEntry> {
        val cards = document.select(
            ".mrm-r-item, .page-item-detail, .c-tabs-item__content, .manga__item, .manga-item",
        )
        val known = cards.mapNotNull { card ->
            card.select("a[href]").firstNotNullOfOrNull { entry(it, card, baseUrl) }
        }.distinctBy { it.url }
        if (known.isNotEmpty()) return known

        // Support alternate responsive layouts without treating chapters or navigation as manga.
        val root = document.selectFirst("main, [role=main], #content, .mrm-results__grid") ?: document.body()
        val links = root.select("a[href]").mapNotNull { link ->
            if (link.parents().any { it.tagName() in setOf("nav", "header", "footer", "aside") }) {
                return@mapNotNull null
            }
            seriesUrl(link, baseUrl)?.let { it to link }
        }.groupBy({ it.first }, { it.second })
        // A cover and its title are often separate anchors for the same series.
        return links.mapNotNull { (url, anchors) ->
            val cover = anchors.firstNotNullOfOrNull { imageUrl(it.selectFirst("img")) }
            val heading = anchors.firstNotNullOfOrNull { link ->
                link.selectFirst("h2, h3, h4")?.text()?.takeIf(String::isNotBlank)
                    ?: link.parent()?.takeIf { it.tagName() in setOf("h2", "h3", "h4") }?.text()?.takeIf(String::isNotBlank)
            }
            if (cover == null && heading == null) return@mapNotNull null
            val title = heading ?: anchors.firstNotNullOfOrNull { link ->
                sequenceOf(link.attr("title"), link.text(), link.selectFirst("img")?.attr("alt"))
                    .filterNotNull().map(String::trim).firstOrNull(String::isNotEmpty)
            } ?: return@mapNotNull null
            CatalogueEntry(url, title, cover)
        }
    }

    fun hasNext(document: Document): Boolean = document.selectFirst("a[rel=next], a.next, .mrm-pager__btn[rel=next], .pagination a.next") != null

    fun isExplicitlyEmpty(document: Document): Boolean = document.select(".mrm-results__empty, .no-results, .not-found, .c-blog__empty, #no-results")
        .any { emptyText.containsMatchIn(it.text()) }
}
