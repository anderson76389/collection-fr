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

    fun bestCover(image: Element?): String? {
        if (image == null) return null
        fun resolve(value: String): String? {
            if (value.isBlank()) return null
            val url = runCatching { URI(image.baseUri()).resolve(value.trim()) }.getOrNull() ?: return null
            if (url.host == null || url.scheme !in setOf("https", "http")) return null
            val path = url.path.orEmpty().lowercase()
            if ("placeholder" in path || "no-cover" in path || path.endsWith("/loading.gif")) return null
            return url.toString()
        }

        val original = sequenceOf("data-full", "data-full-src", "data-large", "data-large-src")
            .firstNotNullOfOrNull { resolve(image.attr(it)) }
        val picture = image.parents().firstOrNull { it.tagName() == "picture" }
        val candidates = (listOf(image) + picture?.select("source").orEmpty())
            .flatMap { listOf(it.attr("data-srcset"), it.attr("srcset")) }
            .flatMap { it.split(',') }
            .mapNotNull { candidate ->
                val parts = candidate.trim().split(Regex("""\s+"""), limit = 2)
                val url = resolve(parts.first()) ?: return@mapNotNull null
                val descriptor = parts.getOrNull(1).orEmpty().trim()
                val rank = when {
                    descriptor.endsWith("w") -> descriptor.dropLast(1).toDoubleOrNull() ?: 0.0
                    descriptor.endsWith("x") -> (descriptor.dropLast(1).toDoubleOrNull() ?: 0.0) * 400
                    else -> 0.0
                }
                url to rank
            }
        return original ?: candidates.maxByOrNull { it.second }?.first
            ?: sequenceOf("data-original", "data-src", "data-lazy-src", "src")
                .firstNotNullOfOrNull { resolve(image.attr(it)) }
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
        return CatalogueEntry(url, title, bestCover(image))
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
            val cover = anchors.firstNotNullOfOrNull { bestCover(it.selectFirst("img")) }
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
