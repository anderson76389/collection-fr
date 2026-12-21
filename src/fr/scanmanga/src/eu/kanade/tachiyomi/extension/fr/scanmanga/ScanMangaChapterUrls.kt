package eu.kanade.tachiyomi.extension.fr.scanmanga

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

internal object ScanMangaChapterUrls {
    fun storageUrl(baseUrl: String, absoluteUrl: String): String {
        val base = baseUrl.toHttpUrl()
        val chapter = absoluteUrl.toHttpUrl()
        // The canonical Scan-Manga host is www.<site-domain> (or the bare domain).
        // Avoid a public-suffix database lookup for this fixed host alias.
        val domain = base.host.removePrefix("www.")
        if (chapter.host != base.host && chapter.host != "m.$domain") return absoluteUrl
        // Preserve the existing relative identifier for the two historical hosts.
        return chapter.encodedPath + (chapter.encodedQuery?.let { "?$it" } ?: "")
    }

    fun resolve(baseUrl: String, storedUrl: String): String {
        val base = baseUrl.toHttpUrl()
        val chapter = base.resolve(storedUrl) ?: throw IOException("Scan-Manga : adresse du chapitre invalide.")
        // Mihon stores relative chapter IDs. Go directly to the mobile reader
        // for those IDs, preserving explicit links, encoding and query parameters.
        if (storedUrl.startsWith("/") && !storedUrl.startsWith("//") && chapter.host == "www.scan-manga.com") {
            return alternateChapterUrl(chapter.toString()) ?: chapter.toString()
        }
        return chapter.toString()
    }

    // Only the two historical hosts are equivalent. Never guess a different chapter
    // or retry a refused reader API request on another server.
    fun alternateChapterUrl(url: String): String? {
        val chapter = url.toHttpUrlOrNull() ?: return null
        if (chapter.scheme != "https" || chapter.port != 443 ||
            chapter.username.isNotEmpty() || chapter.password.isNotEmpty() ||
            !chapter.encodedPath.startsWith("/lecture-en-ligne/") || chapterId(url) == null
        ) {
            return null
        }
        val host = when (chapter.host) {
            "www.scan-manga.com" -> "m.scan-manga.com"
            "m.scan-manga.com" -> "www.scan-manga.com"
            else -> return null
        }
        return chapter.newBuilder().host(host).build().toString()
    }

    fun chapterId(url: String): Int? = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull()
        ?.substringAfterLast('_')?.substringBefore('.')?.toIntOrNull()
}
