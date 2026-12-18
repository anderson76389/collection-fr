package eu.kanade.tachiyomi.extension.fr.dassouscan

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
import keiyoushi.source.KeiSource
import keiyoushi.utils.asJsoup
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.tryParseDate
import keiyoushi.utils.tryParseDateTime
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.jsoup.nodes.Document
import java.io.IOException
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Source
abstract class DassouScan :
    KeiSource(),
    ConfigurableSource {

    private val preferences by getPreferencesLazy()
    private val documents = RecentDocuments()

    private suspend fun document(url: String): Document = documents.get(url) {
        val referer = if ("/chapitre-" in url) url.substringBeforeLast("/chapitre-") else "$baseUrl/catalogue"
        val page = client.get(url, headers.newBuilder().set("Referer", referer).build()).asJsoup()
        if (page.selectFirst("#challenge-form, #cf-challenge-running") != null || page.title().startsWith("Just a moment")) {
            throw IOException("Dassou Scan demande une vérification dans la WebView.")
        }
        if ("/chapitre-" !in url && !DassouCatalogue.isWork(page)) {
            throw IOException("Fiche Dassou Scan absente. Ouvrez la série dans la WebView pour vérifier son accès.")
        }
        page
    }

    private suspend fun workDocument(manga: SManga): Document {
        val url = getMangaUrl(manga)
        try {
            return document(url)
        } catch (error: HttpException) {
            if (error.code != 404 && error.code != 410) throw error
            val title = manga.title.trim()
            if (title.isBlank()) throw error
            val search = "$baseUrl/catalogue".toHttpUrl().newBuilder().addQueryParameter("q", title).build()
            val replacement = DassouCatalogue.findExact(client.get(search).asJsoup(), title)
                ?.takeUnless { it.trimEnd('/') == url.trimEnd('/') } ?: throw error
            return document(siteUrl(replacement))
        }
    }

    private fun siteUrl(path: String): String {
        val url = baseUrl.toHttpUrl().resolve(path) ?: throw IOException("Lien Dassou Scan invalide.")
        require(url.host.removePrefix("www.") == baseUrl.toHttpUrl().host)
        return url.newBuilder().scheme("https").host(baseUrl.toHttpUrl().host).fragment(null).build().toString()
    }

    override fun getMangaUrl(manga: SManga): String {
        val url = siteUrl(manga.url).toHttpUrl()
        return url.newBuilder().query(null).encodedPath(url.encodedPath.substringBefore("/chapitre-").trimEnd('/')).build().toString()
    }

    override fun getChapterUrl(chapter: SChapter) = siteUrl(chapter.url)

    private val hidePremium: Boolean
        get() = preferences.getBoolean(PREF_HIDE_PREMIUM, true)

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_HIDE_PREMIUM
            title = "Masquer les chapitres premium"
            summary = "Masquer les chapitres verrouillés en accès anticipé payant"
            setDefaultValue(true)
        }.also(screen::addPreference)
    }

    private val dateTimeFormat = DateTimeFormatter.ofPattern("d MMMM yyyy 'à' HH:mm", Locale.FRENCH)
    private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.FRENCH)
    private val zoneId = ZoneId.of("Europe/Paris")

    // ============================== Popular ==============================

    override suspend fun getPopularManga(page: Int): MangasPage {
        val url = "$baseUrl/catalogue".toHttpUrl().newBuilder().apply {
            addQueryParameter("tri", "popular")
            if (page > 1) {
                addQueryParameter("page", page.toString())
            }
        }.build()

        return parseCatalogue(client.get(url).asJsoup())
    }

    // ============================== Latest ===============================

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val url = "$baseUrl/catalogue".toHttpUrl().newBuilder().apply {
            addQueryParameter("tri", "latest")
            if (page > 1) {
                addQueryParameter("page", page.toString())
            }
        }.build()

        return parseCatalogue(client.get(url).asJsoup())
    }

    // ============================== Search ===============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = "$baseUrl/catalogue".toHttpUrl().newBuilder().apply {
            addQueryParameter("q", query)
            if (page > 1) {
                addQueryParameter("page", page.toString())
            }
        }.build()

        return parseCatalogue(client.get(url).asJsoup())
    }

    private fun parseCatalogue(document: Document): MangasPage {
        val mangas = DassouCatalogue.entries(document).map { entry ->
            SManga.create().apply {
                title = entry.title
                setUrlWithoutDomain(entry.url)
                thumbnail_url = entry.cover
            }
        }

        val hasNextPage = document.selectFirst("a.dsc-cat__pager-btn[href]:contains(Suivant)") != null

        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Details ==============================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) {
            return null
        }
        if (url.pathSegments.firstOrNull() != "manga" || url.pathSegments.count { it.isNotBlank() } != 2) {
            return null
        }
        return parseMangaDetails(document(url.toString()))
    }

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = workDocument(manga)
        return SMangaUpdate(
            if (fetchDetails) parseMangaDetails(document).apply { url = manga.url } else manga,
            if (fetchChapters) parseChapterList(document).ifEmpty { chapters } else chapters,
        )
    }

    private fun parseMangaDetails(document: Document): SManga = SManga.create().apply {
        setUrlWithoutDomain(document.location())
        title = document.selectFirst("h1.dsc-mf__title")?.text()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("main h1, h1")?.text()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" — ")
            ?: throw IOException("Fiche Dassou Scan indisponible. Vérifiez la page dans la WebView.")
        val synopsis = document.selectFirst(".dsc-mf__synopsis-text, [data-dsc-mf-synopsis]")
        description = synopsis?.attr("data-full")?.ifBlank { synopsis.text() }
            ?: document.selectFirst("meta[name=description]")?.attr("content")
        status = when (document.selectFirst(".dsc-mf__status")?.text()?.lowercase()) {
            "en cours" -> SManga.ONGOING
            "terminé", "terminée" -> SManga.COMPLETED
            else -> SManga.UNKNOWN
        }
        genre = document.select(".dsc-mf__tags a.dsc-mf__tag").joinToString { it.text() }

        thumbnail_url = document.selectFirst(".dsc-mf__cover img")?.absUrl("src")
            ?: document.selectFirst("meta[property=og:image]")?.absUrl("content")
    }

    // ============================= Chapters ==============================

    private fun parseChapterList(document: Document): List<SChapter> {
        val entries = DassouCatalogue.chapters(document)
        val visible = entries.filterNot { it.locked && hidePremium }
        return visible.map { entry ->
            SChapter.create().apply {
                setUrlWithoutDomain(entry.url)
                name = if (entry.locked) "🔒 ${entry.name}" else entry.name
                entry.number?.let { chapter_number = it }
                date_upload = runCatching { OffsetDateTime.parse(entry.timestamp).toInstant().toEpochMilli() }.getOrNull()
                    ?: if ('à' in entry.date) dateTimeFormat.tryParseDateTime(entry.date, zoneId) else dateFormat.tryParseDate(entry.date, zoneId)
            }
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val images = DassouCatalogue.pages(document(url))
        if (images.isEmpty()) throw IOException("Aucune page disponible. Vérifiez l’accès au chapitre dans la WebView.")
        return images.mapIndexed { index, image -> Page(index, url, image) }
    }

    override fun imageRequest(page: Page): Request = super.imageRequest(page).newBuilder()
        .header("Referer", page.url.ifBlank { "$baseUrl/" })
        .build()

    companion object {
        private const val PREF_HIDE_PREMIUM = "pref_hide_premium"
    }
}
