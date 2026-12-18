package eu.kanade.tachiyomi.extension.fr.scanmanga

import android.util.Base64
import android.webkit.WebSettings
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import keiyoushi.annotation.Source
import keiyoushi.utils.applicationContext
import keiyoushi.utils.asJsoup
import keiyoushi.utils.inflate
import keiyoushi.utils.parseAs
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import rx.Observable
import rx.schedulers.Schedulers
import java.io.IOException
import java.util.concurrent.TimeUnit

@Source
abstract class ScanManga : HttpSource() {

    private val domain = baseUrl.toHttpUrl().topPrivateDomain()!!
    private val baseSearchUrl = "https://bqj.$domain/search/quick.json"

    override val supportsLatest = true

    private val stripEmptyXRequestedWith = Interceptor { chain ->
        val request = chain.request()
        val header = request.header("X-Requested-With")
        if (header != null && header.isEmpty()) {
            chain.proceed(request.newBuilder().removeHeader("X-Requested-With").build())
        } else {
            chain.proceed(request)
        }
    }

    override val client = super.client.newBuilder()
        .callTimeout(35, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (!ScanMangaCovers.isReference(request.url) || request.url.topPrivateDomain() != domain) {
                return@addInterceptor chain.proceed(request)
            }
            val seriesUrl = request.url.newBuilder().apply {
                // Stored Mihon cover references can still contain the retired mobile host.
                if (request.url.host == "m.$domain") host(baseUrl.toHttpUrl().host)
            }.fragment(null).build()
            val fallback = ScanMangaCovers.fallback(request.url)
            val cover = try {
                chain.proceed(GET(seriesUrl.toString(), headers)).use { response ->
                    if (!response.isSuccessful) null else response.asJsoup().seriesCover()
                }?.toHttpUrlOrNull()?.takeIf { it.scheme == "https" && it.topPrivateDomain() == domain }?.toString()
            } catch (_: IOException) {
                null
            }
            val selected = cover ?: fallback ?: throw IOException("Couverture originale Scan-Manga indisponible.")
            val imageRequest = request.newBuilder().url(selected).header("Referer", seriesUrl.toString()).build()
            val image = chain.proceed(imageRequest)
            if (!image.isSuccessful && fallback != null && fallback != selected && image.code in listOf(404, 410)) {
                image.close()
                return@addInterceptor chain.proceed(imageRequest.newBuilder().url(fallback).build())
            }
            image
        }
        .addNetworkInterceptor(stripEmptyXRequestedWith)
        .addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if ("/lelsec" in response.request.url.encodedPath) {
                response.close()
                throw IOException("Le site a refusé l’image de cette page.")
            }
            response
        }
        .build()

    // Match the user agent of the installed Android WebView across both HTTP and
    // the reader. A hard-coded desktop UA differs from the real verified browser.
    private val readerUserAgent by lazy { WebSettings.getDefaultUserAgent(applicationContext) }

    private val readerHeaders by lazy {
        headers.newBuilder()
            .set("User-Agent", readerUserAgent)
            .build()
    }

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("upgrade-insecure-requests", "1")
        .add(
            "accept",
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
        )
        .add("sec-fetch-site", "none")
        .add("accept-language", "fr-FR,fr;q=0.9,en-US;q=0.8,en;q=0.7")
        .add("X-Requested-With", "")

    private fun Element.coverUrl(): String? = ScanMangaCovers.bestCover(this)

    private fun Document.seriesCover(): String? = ScanMangaCovers.detail(this)

    private fun seriesCoverUrl(url: String, thumbnail: String? = null): String = ScanMangaCovers.reference(url, thumbnail)

    // Popular
    override fun popularMangaRequest(page: Int): Request = GET("$baseUrl/TOP-Manga-Webtoon-47.html", headers)

    override fun popularMangaParse(response: Response): MangasPage {
        val document = response.asJsoup()
        val mobileElements = document.select("#carouselTOPContainer div.top")
        val mangas = if (mobileElements.isNotEmpty()) {
            mobileElements.map { element ->
                SManga.create().apply {
                    val link = element.selectFirst("a.atop")!!

                    title = link.text()
                    setUrlWithoutDomain(link.absUrl("href"))
                    thumbnail_url = seriesCoverUrl(link.absUrl("href"), element.selectFirst("img")?.coverUrl())
                }
            }
        } else {
            document.select("div.image_manga.image_listing").map { element ->
                SManga.create().apply {
                    val link = element.selectFirst("a[href]")!!
                    val img = element.selectFirst("img")

                    setUrlWithoutDomain(link.absUrl("href"))
                    title = img?.attr("title")?.takeIf { it.isNotEmpty() } ?: link.text()
                    thumbnail_url = seriesCoverUrl(link.absUrl("href"), element.selectFirst("img")?.coverUrl())
                }
            }
        }

        return MangasPage(mangas, false)
    }

    // Latest
    override fun latestUpdatesRequest(page: Int): Request = GET(baseUrl, headers)

    override fun latestUpdatesParse(response: Response): MangasPage {
        val document = response.asJsoup()
        val mobileElements = document.select("#content_news .publi")
        val mangas = if (mobileElements.isNotEmpty()) {
            mobileElements.map { element ->
                SManga.create().apply {
                    val link = element.selectFirst("a.l_manga")!!

                    title = link.text()
                    setUrlWithoutDomain(link.absUrl("href"))
                    thumbnail_url = seriesCoverUrl(link.absUrl("href"), element.selectFirst("img")?.coverUrl())
                }
            }
        } else {
            document.select("div.listing:has(a.nom_manga)").map { element ->
                SManga.create().apply {
                    val link = element.selectFirst("a.nom_manga")!!

                    title = link.text()
                    setUrlWithoutDomain(link.absUrl("href"))
                    thumbnail_url = seriesCoverUrl(link.absUrl("href"), element.selectFirst("img")?.coverUrl())
                }
            }
        }

        return MangasPage(mangas, false)
    }

    // Search
    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val url = baseSearchUrl
            .toHttpUrl().newBuilder()
            .addQueryParameter("term", query.trim())
            .build()
            .toString()

        val newHeaders = headers.newBuilder()
            .set("Accept", "application/json, text/plain, */*")
            .set("Content-Type", "application/json; charset=UTF-8")
            .set("Referer", "$baseUrl/")
            .set("Origin", baseUrl)
            .removeAll("upgrade-insecure-requests")
            .build()

        return GET(url, newHeaders)
    }

    override fun searchMangaParse(response: Response): MangasPage {
        val query = response.request.url.queryParameter("term").orEmpty().trim()
        val json = response.body.string().trim()
        val items = if (json.isBlank() || json == "[]") emptyList() else json.parseAs<MangaSearchDto>().title.orEmpty()
        val mangas = items.mapNotNull { item ->
            val series = baseUrl.toHttpUrl().resolve(item.url) ?: return@mapNotNull null
            if (series.topPrivateDomain() != domain || item.nom_match.isBlank()) return@mapNotNull null
            SManga.create().apply {
                title = item.nom_match
                setUrlWithoutDomain(series.toString())
                val thumbnail = item.image.toHttpUrlOrNull()?.toString()
                    ?: item.image.takeIf(String::isNotBlank)?.let { image -> "https://static.$domain/img/manga/${image.trimStart('/')}" }
                thumbnail_url = seriesCoverUrl(series.toString(), thumbnail)
            }
        }.distinctBy { it.url }
        if (mangas.isNotEmpty() || query.isBlank()) return MangasPage(mangas, false)

        // The ordinary public series directory can still contain matching titles
        // when quick search returns an empty result. Never replay a refused request.
        val directory = client.newCall(GET("$baseUrl/scanlation/liste_series.html", headers)).execute().use { result ->
            if (!result.isSuccessful) return MangasPage(emptyList(), false)
            result.asJsoup()
        }
        val fallback = ScanMangaPublicSearch.parse(directory, query, domain).map { item ->
            SManga.create().apply {
                title = item.title
                setUrlWithoutDomain(item.url)
                thumbnail_url = seriesCoverUrl(item.url, item.thumbnail)
            }
        }
        return MangasPage(fallback, false)
    }

    // Details
    override fun mangaDetailsParse(response: Response): SManga {
        val document = response.asJsoup()

        return SManga.create().apply {
            title = document.selectFirst("h1.main_title[itemprop=name]")?.text()?.takeIf { it.isNotEmpty() }
                ?: document.selectFirst("[itemprop=name][content]")?.attr("content")?.takeIf { it.isNotEmpty() }
                ?: document.selectFirst("h1")!!.text()
            author = document.selectFirst("div[itemprop=author]")?.parent()?.ownText()?.takeIf { it.isNotEmpty() }
                ?: document.selectFirst("li[itemprop=author]")?.text()
            description = document.selectFirst("div.titres_desc[itemprop=description]")?.text()?.takeIf { it.isNotEmpty() }
                ?: document.selectFirst("p[itemprop=description]")?.text()
            genre = document.selectFirst("div.titres_souspart span[itemprop=genre]")?.text()?.takeIf { it.isNotEmpty() }
                ?: document.selectFirst("li[itemprop=genre]")?.text()

            val statutText = document.select("div.titres_souspart")
                .firstOrNull {
                    it.ownText().contains("En cours", ignoreCase = true) ||
                        it.ownText().contains("Termin", ignoreCase = true)
                }
                ?.ownText()
                ?: document.select("div.titre_volume_manga span").text()
            status = when {
                statutText.contains("En cours", ignoreCase = true) -> SManga.ONGOING
                statutText.contains("Termin", ignoreCase = true) -> SManga.COMPLETED
                else -> SManga.UNKNOWN
            }

            thumbnail_url = document.seriesCover()
        }
    }

    // Chapters
    override fun chapterListParse(response: Response): List<SChapter> {
        val document = response.asJsoup()
        val mobileElements = document.select("div.chapt_m")
        return if (mobileElements.isNotEmpty()) {
            mobileElements.mapNotNull { element ->
                val link = element.selectFirst("td.publimg span.i a[href]") ?: return@mapNotNull null
                val chapterUrl = link.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
                if (chapterUrl.topPrivateDomain() != domain || !chapterUrl.encodedPath.startsWith("/lecture-en-ligne/")) return@mapNotNull null
                val chapterName = link.text()
                val extraTitle = element.selectFirst("td.publititle")?.text()

                SChapter.create().apply {
                    name = if (!extraTitle.isNullOrEmpty()) "$chapterName - $extraTitle" else chapterName
                    setChapterUrl(chapterUrl.toString())
                }
            }.also { chapters ->
                if (chapters.isEmpty() && document.selectFirst("a[href*=/plateforme-]") != null) {
                    throw IOException("Licencié : chapitres disponibles uniquement chez les éditeurs indiqués sur le site.")
                }
            }
        } else {
            document.select("li.chapitre").mapNotNull { element ->
                val link = element.selectFirst("div.chapitre_nom a[href]") ?: return@mapNotNull null
                val chapterUrl = link.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
                if (chapterUrl.topPrivateDomain() != domain || !chapterUrl.encodedPath.startsWith("/lecture-en-ligne/")) return@mapNotNull null

                SChapter.create().apply {
                    name = link.text()
                    setChapterUrl(chapterUrl.toString())
                }
            }
        }
    }

    private fun SChapter.setChapterUrl(absoluteUrl: String) {
        url = ScanMangaChapterUrls.storageUrl(baseUrl, absoluteUrl)
    }

    override fun getChapterUrl(chapter: SChapter): String = ScanMangaChapterUrls.resolve(baseUrl, chapter.url)

    // Pages
    private fun dataAPI(data: String, idc: Int): UrlPayload {
        val raw = data.trim()
        val payload = if (raw.startsWith("\"")) raw.parseAs<String>().trim() else raw
        check(payload.isNotEmpty()) {
            "Scan-Manga : réponse API lecteur vide, impossible de récupérer les pages."
        }
        if (payload.startsWith("{")) {
            // Some reader responses are already JSON rather than compressed text.
            return try {
                payload.parseAs<UrlPayload>()
            } catch (e: Exception) {
                throw IOException("Scan-Manga : réponse JSON du lecteur invalide.", e)
            }
        }
        if (payload.startsWith("<")) {
            throw IOException("Scan-Manga : le serveur n'a pas transmis les données du lecteur attendues.")
        }

        // Use the full zlib stream, as upstream does; a single inflate call can truncate it.
        val inflated = try {
            String(Base64.decode(payload, Base64.DEFAULT).inflate(), Charsets.UTF_8)
        } catch (e: Exception) {
            throw IOException("Scan-Manga : réponse du lecteur invalide ou incomplète.", e)
        }
        check(inflated.isNotEmpty()) { "Scan-Manga : données API lecteur décompressées vides." }

        // Step 3: Remove trailing hex string and reverse
        val hexIdc = idc.toString(16)
        val cleaned = inflated.removeSuffix(hexIdc)
        val reversed = cleaned.reversed()

        // Step 4: Base64 decode and parse JSON
        val finalJsonStr = String(Base64.decode(reversed, Base64.DEFAULT)).trim()
        check(finalJsonStr.startsWith("{")) {
            "Scan-Manga : réponse JSON des pages absente ou invalide."
        }
        return finalJsonStr.parseAs<UrlPayload>()
    }

    override fun fetchPageList(chapter: SChapter): Observable<List<Page>> = Observable.fromCallable {
        val chapterUrl = getChapterUrl(chapter)
        val chapterHost = chapterUrl.toHttpUrl()
        if (chapterHost.topPrivateDomain() != domain) {
            throw IOException("Ce chapitre est hébergé sur ${chapterHost.host}, en dehors de Scan-Manga.")
        }
        fetchPagesFromSiteReader(chapterUrl)
    }.subscribeOn(Schedulers.io()).timeout(25, TimeUnit.SECONDS)

    private fun fetchPagesFromSiteReader(chapterUrl: String): List<Page> {
        val chapterId = ScanMangaChapterUrls.chapterId(chapterUrl)
            ?: throw IllegalStateException("Scan-Manga : identifiant du chapitre introuvable.")
        val captured = try {
            ScanMangaReader.capture(chapterUrl, chapterId, readerUserAgent)
        } catch (e: ScanMangaReader.ChallengeRequired) {
            throw IOException(
                "Scan-Manga exige une vérification Cloudflare. Ouvrez la WebView depuis la fiche, validez la vérification, puis réessayez.",
                e,
            )
        }
        // Decode the original response returned to the site's chapter reader.
        return dataAPI(captured.body, chapterId).generateImageUrls().mapIndexed { index, url ->
            Page(index, url = captured.chapterUrl, imageUrl = url)
        }.also { check(it.isNotEmpty()) { "Scan-Manga : aucune page disponible." } }
    }

    override fun pageListParse(response: Response): List<Page> = throw UnsupportedOperationException()

    override fun imageUrlParse(response: Response): String = throw UnsupportedOperationException()

    override fun imageRequest(page: Page): Request {
        // Scan-Manga's image CDN expects the same CORS/XHR headers as its web reader,
        // not a browser image-navigation request (which can return HTTP 403).
        val imgHeaders = readerHeaders.newBuilder()
            .set("Accept", "*/*")
            .set("Sec-Fetch-Mode", "cors")
            .set("Sec-Fetch-Dest", "empty")
            .set("Sec-Fetch-Site", "same-site")
            .set("Origin", page.url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}" } ?: baseUrl)
            .set("Referer", page.url.takeIf { it.toHttpUrlOrNull() != null } ?: "$baseUrl/")
            .build()

        return GET(page.imageUrl!!, imgHeaders)
    }
}
