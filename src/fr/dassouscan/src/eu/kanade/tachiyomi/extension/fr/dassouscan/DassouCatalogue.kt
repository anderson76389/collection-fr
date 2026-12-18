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

    fun isWork(document: Document) = document.selectFirst(
        "h1.dsc-mf__title, .dsc-mf__synopsis-text, .dsc-manga-chapter-block, [data-chapter-num], .dsc-mf__cover",
    ) != null || (document.selectFirst("h1") != null && document.selectFirst("a[href*=/chapitre-]") != null)

    fun findExact(document: Document, title: String): String? = entries(document)
        .singleOrNull { it.title.trim().equals(title.trim(), ignoreCase = true) }?.url

    data class Chapter(val url: String, val name: String, val number: Float?, val locked: Boolean, val date: String, val timestamp: String)

    private val chapterPath = Regex("""/chapitre-(\d+(?:[.,-]\d+)?)""")

    fun chapters(document: Document): List<Chapter> {
        val work = document.location().substringBefore('?').trimEnd('/')
        val rows = document.select(".dsc-manga-chapter-block, .chapter-row, [data-chapter-num]")
        val candidates = rows.ifEmpty { document.select("a[href*=/chapitre-]") }
        return candidates.mapNotNull { row ->
            val link = row.selectFirst("a[href*=/chapitre-]") ?: return@mapNotNull null
            val url = link.absUrl("href")
            if (!url.startsWith("$work/chapitre-")) return@mapNotNull null
            val raw = row.attr("data-chapter-num").ifBlank { chapterPath.find(url)?.groupValues?.get(1).orEmpty() }
            val label = row.selectFirst(".chapter-title")?.ownText().orEmpty().ifBlank {
                if (raw.isNotEmpty()) "Chapitre $raw" else link.text()
            }
            val locked = row.hasClass("chapter--locked") || link.hasClass("is-locked") ||
                row.selectFirst(".dsc-ch-hl__access--premium, .dsc-ch-hl__tag--soon, a[href*=/inscription/]") != null
            val time = row.selectFirst("time[datetime], .chapter-info")
            Chapter(
                url,
                label,
                raw.replace(',', '.').replace('-', '.').toFloatOrNull(),
                locked,
                time?.text().orEmpty(),
                time?.attr("datetime").orEmpty(),
            )
        }.distinctBy { it.url.trimEnd('/') }.sortedByDescending { it.number }
    }

    fun pages(document: Document) = document.select(
        "img.dsc-chapter-strip-img, .dsc-chapter-page img[data-dsc-page-index], #dsc-chapter-reader-content img[data-src]",
    ).mapNotNull { image ->
        listOf("data-src", "data-dsc-offline-url", "data-lazy-src", "src")
            .firstNotNullOfOrNull { key -> image.absUrl(key).takeIf { it.startsWith("https://") || it.startsWith("http://") } }
    }.distinct()
}
