package eu.kanade.tachiyomi.extension.fr.scanmanga

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

internal object ScanMangaChapterUrls {
    fun storageUrl(baseUrl: String, absoluteUrl: String): String {
        val base = baseUrl.toHttpUrl()
        val chapter = absoluteUrl.toHttpUrl()
        val domain = base.topPrivateDomain()
        if (chapter.host != base.host && chapter.host != "m.$domain") return absoluteUrl
        // Preserve the existing relative identifier for the two historical hosts.
        return chapter.encodedPath + (chapter.encodedQuery?.let { "?$it" } ?: "")
    }

    fun resolve(baseUrl: String, storedUrl: String): String {
        val base = baseUrl.toHttpUrl()
        val chapter = base.resolve(storedUrl) ?: throw IOException("Scan-Manga : adresse du chapitre invalide.")
        // Do not rewrite any other explicitly published chapter host.
        return if (chapter.host == "m.${base.topPrivateDomain()}") {
            chapter.newBuilder().host(base.host).build().toString()
        } else {
            chapter.toString()
        }
    }

    fun chapterId(url: String): Int? = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull()
        ?.substringAfterLast('_')?.substringBefore('.')?.toIntOrNull()
}
