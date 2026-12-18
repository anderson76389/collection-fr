package eu.kanade.tachiyomi.extension.fr.dassouscan

import org.jsoup.nodes.Document

internal object DassouCatalogue {
    data class Entry(val title: String, val url: String, val cover: String?)

    fun entries(document: Document) = document.select("article.ap-rel, article.dsc-cat-card").mapNotNull { card ->
        val heading = card.selectFirst("a.ap-rel__title, .dsc-cat-card__title a")
        val title = card.attr("data-title").ifBlank { heading?.text().orEmpty() }
        val link = heading ?: card.selectFirst("a.ap-rel__cover, a.dsc-cat-card__cover-link, a.dsc-cat-card__open")
        val url = link?.absUrl("href").orEmpty()
        if (title.isBlank() || url.isBlank()) return@mapNotNull null
        val image = card.selectFirst(".ap-rel__cover img, .dsc-cat-card__cover img")
        val cover = image?.absUrl("data-src")?.takeIf { it.isNotBlank() } ?: image?.absUrl("src")
        Entry(title, url, cover)
    }.distinctBy { it.url }
}
