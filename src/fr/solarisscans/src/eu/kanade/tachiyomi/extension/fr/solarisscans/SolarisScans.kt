package eu.kanade.tachiyomi.extension.fr.solarisscans

import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.textOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Source
abstract class SolarisScans :
    KeiSource(),
    ConfigurableSource {
    private val preferences by getPreferencesLazy()

    private val hidePremium: Boolean
        get() = preferences.getBoolean(PREF_HIDE_PREMIUM, true)

    override fun OkHttpClient.Builder.configureClient() = apply {
        // Like Keiyoushi, keep requests to the manga catalogue/chapters limited.
        // But cover images can be served by this host or a CDN: delaying every image
        // behind the same two-requests-per-second limiter makes grids render slowly.
        rateLimit(2) { url ->
            url.host == baseUrl.toHttpUrl().host && url.pathSegments.firstOrNull() == "manga"
        }
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_HIDE_PREMIUM
            title = "Masquer les chapitres premium"
            summary = "Masquer les chapitres verrouillés en accès anticipé payant"
            setDefaultValue(true)
        }.also(screen::addPreference)
    }

    override suspend fun getPopularManga(page: Int): MangasPage = catalog(page, query = "", sort = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage = catalog(page, query = "", sort = "recent")

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.toUriPart() ?: "popular"
        val statuses = filters.firstInstanceOrNull<StatusFilter>()?.toUriParts().orEmpty()
        val origins = filters.firstInstanceOrNull<TypeFilter>()?.toUriParts().orEmpty()
        return catalog(page, query.trim(), sort, statuses, origins)
    }

    private suspend fun catalog(
        page: Int,
        query: String,
        sort: String,
        statuses: List<String> = emptyList(),
        origins: List<String> = emptyList(),
    ): MangasPage {
        val host = baseUrl.toHttpUrl().host
        // Use the site's actual catalogue form instead of guessing extra query parameters.
        val url = "$baseUrl/manga/".toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) {
                addQueryParameter("catalog_q", query)
            }
            addQueryParameter("catalog_sort", sort)
            statuses.forEach { addQueryParameter("catalog_status[]", it) }
            origins.forEach { addQueryParameter("catalog_origin[]", it) }
            if (page > 1) {
                addQueryParameter("catalog_page", page.toString())
            }
        }.build()

        val document = client.get(
            url,
            headers.newBuilder()
                .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .set("Referer", "$baseUrl/manga/")
                .build(),
        ).asJsoup()
        val records = SolarisCatalogue.parse(document, host, query)
        val mangas = records.map { item ->
            SManga.create().apply {
                title = item.title
                setUrlWithoutDomain(item.url)
                thumbnail_url = imageUrl(item.cover)
            }
        }
        return MangasPage(mangas, records.isNotEmpty() && SolarisCatalogue.hasNextPage(document, host, page))
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) {
            return null
        }
        if (url.pathSegments.getOrNull(0)?.lowercase() != "manga") {
            return null
        }
        val slug = url.pathSegments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val mangaUrl = "/manga/$slug/"
        val manga = SManga.create().apply { this.url = mangaUrl }
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false)
            .manga
            .apply { this.url = mangaUrl }
    }

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga)).asJsoup()
        val updatedManga = if (fetchDetails) parseDetails(document, manga.url) else manga
        val updatedChapters = if (fetchChapters) {
            SolarisCatalogue.newestFirst(
                fetchAllChapters(document).ifEmpty { chapters },
                { it.name },
                { it.url },
                { it.chapter_number },
            )
        } else {
            chapters
        }
        return SMangaUpdate(updatedManga, updatedChapters)
    }

    private fun parseDetails(document: Document, preserveUrl: String): SManga = SManga.create().apply {
        setUrlWithoutDomain(document.location())
        if (url.isBlank()) {
            setUrlWithoutDomain(preserveUrl)
        }
        title = document.selectFirst("section.sz-ri-info-card h1, main h1, h1")?.textOrNull()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")
            ?: error("Manga title not found: ${document.location()}")
        thumbnail_url = imageUrl(document.selectFirst(".sz-ri-cover img, main img[alt*=Couverture]"))
            ?: document.selectFirst("meta[property=og:image]")?.absUrl("content")
        description = document.selectFirst("[data-hero-synopsis-full]")?.textOrNull()
            ?: document.selectFirst("[data-hero-synopsis-short]")?.textOrNull()

        val byline = document.select(".sz-ri-byline strong")
        author = byline.getOrNull(0)?.textOrNull()
        artist = byline.getOrNull(1)?.textOrNull()

        val sideValue = { label: String ->
            document.select(".sz-ri-side-info div").firstOrNull {
                it.selectFirst("span")?.text()?.equals(label, ignoreCase = true) == true
            }?.selectFirst("strong")?.textOrNull()
        }
        status = sideValue("Statut").toStatus()
        genre = buildList {
            addAll(document.select(".sz-ri-main-genres span").eachText())
            sideValue("Type")?.takeIf { it.isNotBlank() }?.let(::add)
        }.distinctBy { it.lowercase() }.joinToString().ifBlank { null }
    }

    private fun String?.toStatus(): Int {
        val value = this?.lowercase().orEmpty()
        return when {
            "en cours" in value -> SManga.ONGOING
            "termin" in value || "achev" in value -> SManga.COMPLETED
            "pause" in value -> SManga.ON_HIATUS
            "abandon" in value || "annul" in value -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
    }

    private suspend fun fetchAllChapters(firstPage: Document): List<SChapter> {
        val chapters = mutableListOf<SChapter>()
        val seenUrls = LinkedHashSet<String>()
        fun accumulate(entries: List<Pair<SChapter, Boolean>>): Boolean {
            val fresh = entries.filterNot { (chapter, _) -> chapter.url in seenUrls }
            fresh.forEach { (chapter, isPremium) ->
                seenUrls += chapter.url
                if (!isPremium || !hidePremium) {
                    chapters += chapter
                }
            }
            return fresh.isNotEmpty()
        }

        accumulate(parseChapters(firstPage))
        val workId = firstPage.selectFirst("[data-work-page][data-work-id]")?.attr("data-work-id")?.toLongOrNull()
        if (workId != null && firstPage.selectFirst("[data-next-chapters]") != null) {
            var page = 2
            var lastPage = 2
            while (page <= lastPage) {
                val response = client.get("$baseUrl/wp-json/solaris/v2/works/$workId/chapters/render?page=$page").parseAs<JsonObject>()
                lastPage = response.getValue("pages").jsonPrimitive.content.toInt().coerceAtMost(MAX_CHAPTER_PAGES)
                val fragment = Jsoup.parseBodyFragment(response.getValue("html").jsonPrimitive.content, baseUrl)
                accumulate(parseChapters(fragment))
                page++
            }
            return chapters
        }
        val pageMeta = firstPage.selectFirst(".sz-ri-chapter-page-meta")?.text().orEmpty()
        val metaPages = CHAPTER_PAGE_COUNT_REGEX.find(pageMeta)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val linkPages = firstPage.select("a[href*=chapters_page]").mapNotNull {
            it.attr("abs:href").toHttpUrlOrNull()?.queryParameter("chapters_page")?.toIntOrNull()
        }.maxOrNull() ?: 1
        val totalPages = maxOf(metaPages, linkPages)
        val base = firstPage.location().toHttpUrlOrNull() ?: baseUrl.toHttpUrl()
        for (page in 2..totalPages.coerceAtMost(MAX_CHAPTER_PAGES)) {
            val url = base.newBuilder().setQueryParameter("chapters_page", page.toString()).build()
            val document = try {
                client.get(url).asJsoup()
            } catch (e: HttpException) {
                if (e.message?.contains("404") == true) {
                    break
                }
                throw e
            }
            if (!accumulate(parseChapters(document))) {
                break
            }
        }
        return chapters
    }

    private fun parseChapters(document: Document): List<Pair<SChapter, Boolean>> {
        val host = baseUrl.toHttpUrl().host
        return SolarisCatalogue.chapterLinks(document).mapNotNull { element ->
            val href = element.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
            val segments = href.pathSegments.filter { it.isNotBlank() }
            if (href.host != host || segments.size != 3 || segments.first() != "manga" ||
                !segments.last().startsWith("chapitre-", ignoreCase = true)
            ) {
                return@mapNotNull null
            }

            val number = element.attr("data-number").ifBlank { segments.last().removePrefix("chapitre-") }
            val baseName = element.selectFirst(".sw-chapter__content h3, h3, .sz-ri-chapter-body strong, strong")?.textOrNull()
                ?: element.textOrNull()?.takeIf { "chapitre" in it.lowercase() }
                ?: "Chapitre ${number.replace('-', '.').replace(',', '.')}"
            val isPremium = element.classNames().any { "premium" in it.lowercase() } ||
                element.selectFirst(".sz-ri-chapter-premium, .sz-ri-chapter-access, [class*=premium]") != null ||
                element.text().contains("premium", ignoreCase = true)
            val chapter = SChapter.create().apply {
                setUrlWithoutDomain(href.toString())
                name = buildString {
                    if (isPremium) append("🔒 ")
                    append(baseName)
                }
                (SolarisCatalogue.numberFor(baseName, url) ?: SolarisCatalogue.chapterNumber(number))?.let { chapter_number = it }
                date_upload = element.attr("data-recent").toLongOrNull()?.times(1000L) ?: 0L
            }
            chapter to isPremium
        }.distinctBy { it.first.url }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter)
        val document = client.get(chapterUrl).asJsoup()

        // Solaris now serves pages through WordPress' secure image endpoint rather than
        // the old "solaris_chapter_image" URLs. The document already contains the
        // per-page secure URLs, so preserve their order and fetch them directly in Mihon.
        val secureImages = document.select(
            "img[src*=solaris_secure_chapter_page], img[data-src*=solaris_secure_chapter_page], " +
                "img[data-lazy-src*=solaris_secure_chapter_page], img[data-cfsrc*=solaris_secure_chapter_page]",
        ).mapNotNull(::imageUrl)
            .filter { "solaris_secure_chapter_page" in it }
            .distinct()

        val oldPreloaded = document.selectFirst("script#chapter_preloaded_images")?.data().orEmpty()
        val embeddedImages = PRELOADED_IMAGE_REGEX.findAll(oldPreloaded).mapNotNull { match ->
            match.groupValues.getOrNull(1)?.decodeImageUrl(chapterUrl)
        }.toList()

        val imageUrls = when {
            secureImages.isNotEmpty() -> secureImages
            embeddedImages.isNotEmpty() -> embeddedImages
            else -> document.select(".reading-content img.wp-manga-chapter-img, img[alt^=Page ]")
                .mapNotNull(::imageUrl)
                .filter { it.startsWith("https://") || it.startsWith("http://") }
                .distinct()
        }

        if (imageUrls.isEmpty()) {
            throw IllegalStateException("Solaris : aucune image dans le chapitre. Ouvre la WebView pour vérifier la page.")
        }
        return imageUrls.mapIndexed { index, imageUrl ->
            Page(index, url = chapterUrl, imageUrl = imageUrl)
        }
    }

    private fun String.decodeImageUrl(chapterUrl: String): String? {
        val decoded = replace("\\/", "/").replace("&amp;", "&").replace("\\u0026", "&").trim()
        return chapterUrl.toHttpUrl().resolve(decoded)?.toString()
    }

    override fun imageRequest(page: Page): Request = super.imageRequest(page).newBuilder()
        .header("Referer", page.url)
        .build()

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter())

    private fun imageUrl(element: Element?): String? {
        if (element == null) {
            return null
        }
        return element.absUrl("data-src")
            .ifBlank { element.absUrl("data-lazy-src") }
            .ifBlank { element.absUrl("data-cfsrc") }
            .ifBlank { element.absUrl("data-manga-src") }
            .ifBlank { element.absUrl("src") }
            .takeIf { it.isNotBlank() }
    }

    companion object {
        private const val PREF_HIDE_PREMIUM = "pref_hide_premium"
        private const val MAX_CHAPTER_PAGES = 500
        private val CHAPTER_PAGE_COUNT_REGEX = Regex("Page\\s+\\d+\\s+sur\\s+(\\d+)", RegexOption.IGNORE_CASE)
        private val PRELOADED_IMAGE_REGEX = Regex("\"([^\"]*solaris_chapter_image[^\"]*)\"")
    }
}
