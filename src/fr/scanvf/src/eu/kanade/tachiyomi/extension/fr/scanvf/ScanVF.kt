package eu.kanade.tachiyomi.extension.fr.scanvf

import eu.kanade.tachiyomi.multisrc.mmrcms.MMRCMS
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.asObservable
import eu.kanade.tachiyomi.network.asObservableSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.annotation.Source
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.nodes.Document
import rx.Observable
import java.io.IOException
import kotlin.math.min

@Source
abstract class ScanVF : MMRCMS() {

    // The public directory is /manga-list, but individual series remain at /<slug>.
    override val itemPath = "manga"

    override val supportsAdvancedSearch = false

    override fun popularMangaRequest(page: Int): Request = GET("$baseUrl/filterList?page=$page&sortBy=views&asc=false", headers)

    override fun fetchPopularManga(page: Int): Observable<MangasPage> =
        client.newCall(popularMangaRequest(page)).asObservable().flatMap { response ->
            val result = response.use {
                when {
                    it.isSuccessful -> popularMangaParse(it)
                    it.code == 404 || it.code == 410 -> null
                    else -> throw IOException("Scan VF : HTTP ${it.code}")
                }
            }
            if (result != null && result.mangas.isNotEmpty()) {
                Observable.just(result)
            } else {
                // Use the ordinary public directory when the AJAX catalogue is missing.
                client.newCall(GET("$baseUrl/manga-list?page=$page&sortBy=views&asc=false", headers))
                    .asObservableSuccess()
                    .map { popularMangaParse(it) }
            }
        }

    override fun pageListParse(document: Document): List<Page> =
        document.select("#all img")
            .mapNotNull { image -> image.imgAttr().toHttpUrlOrNull()?.toString() }
            .distinct()
            .mapIndexed { index, url -> Page(index, document.location(), url) }
            .also { if (it.isEmpty()) throw IOException("Scan VF : aucune page disponible.") }

    override fun imageRequest(page: Page): Request = super.imageRequest(page).newBuilder()
        .header("Referer", page.url.takeIf { it.toHttpUrlOrNull() != null } ?: "$baseUrl/")
        .build()

    override fun parseSearchDirectory(page: Int): MangasPage {
        val start = min((page - 1) * 24, searchDirectory.size)
        val end = min(page * 24, searchDirectory.size)
        val manga = searchDirectory.subList(start, end)
            .map {
                SManga.create().apply {
                    url = "/${it.data.trimStart('/')}"
                    title = it.value
                    thumbnail_url = guessCover(url, null)
                }
            }
        val hasNextPage = end < searchDirectory.size

        return MangasPage(manga, hasNextPage)
    }
}
