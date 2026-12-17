package eu.kanade.tachiyomi.extension.fr.scanmanga

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

internal object ScanMangaCovers {
    private const val MARKER = "series-cover-v2"
    private const val SITE_DOMAIN = "scan-manga.com"

    private fun isSiteUrl(url: HttpUrl): Boolean = url.scheme == "https" &&
        (url.host == SITE_DOMAIN || url.host.endsWith(".$SITE_DOMAIN"))

    fun reference(series: String, thumbnail: String?): String {
        val url = series.toHttpUrlOrNull() ?: return thumbnail ?: series
        val fallback = thumbnail?.toHttpUrlOrNull()?.takeIf { isSiteUrl(url) && isSiteUrl(it) }
        return url.newBuilder().fragment(MARKER + (fallback?.let { "|$it" } ?: "")).build().toString()
    }

    fun isReference(url: HttpUrl): Boolean = url.fragment == "series-cover" || url.fragment == MARKER || url.fragment?.startsWith("$MARKER|") == true

    fun fallback(url: HttpUrl): String? = url.fragment?.substringAfter('|', "")?.toHttpUrlOrNull()
        ?.takeIf { isSiteUrl(url) && isSiteUrl(it) }?.toString()

    // Prefer the actual portrait on the work's detail page, not a cropped list thumbnail.
    fun detail(document: Document): String? {
        val image = document.selectFirst("div.full_img_serie img[itemprop=image], div.full_img_serie img, img[itemprop=image]")
        val full = image?.let { element ->
            sequenceOf("data-full", "data-full-src", "data-large", "data-large-src")
                .map { element.absUrl(it) }
                .firstOrNull { it.toHttpUrlOrNull() != null }
        }
        val metadata = document.select("meta[itemprop=image], link[itemprop=image]")
            .asSequence().map { it.absUrl(if (it.tagName() == "link") "href" else "content") }
            .firstOrNull { it.toHttpUrlOrNull() != null }
        return full ?: metadata ?: bestCover(image)
            ?: document.selectFirst("meta[property=og:image]")?.absUrl("content")?.takeIf { it.toHttpUrlOrNull() != null }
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
}
