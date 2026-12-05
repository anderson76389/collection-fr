package eu.kanade.tachiyomi.extension.all.manhuarm

import android.util.LruCache
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.extension.all.manhuarm.interceptors.ComposedImageInterceptor
import eu.kanade.tachiyomi.extension.all.manhuarm.interceptors.TranslationInterceptor
import eu.kanade.tachiyomi.extension.all.manhuarm.translator.TranslatorEngine
import eu.kanade.tachiyomi.extension.all.manhuarm.translator.bing.BingTranslator
import eu.kanade.tachiyomi.extension.all.manhuarm.translator.google.GoogleTranslator
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import keiyoushi.annotation.Source
import keiyoushi.lib.i18n.Intl
import keiyoushi.lib.i18n.Intl.Companion.createDefaultMessageFileName
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.utils.asJsoup
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.runWebView
import keiyoushi.utils.toJsonRequestBody
import keiyoushi.utils.toJsonString
import keiyoushi.utils.tryParseDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@Source
abstract class Manhuarm :
    KeiSource(),
    ConfigurableSource {

    private val language = Language("fr", supportNativeTranslation = true)

    private val preferences by getPreferencesLazy()

    private val documents = RecentDocuments()

    private val fontSize get() = preferences.getString(FONT_SIZE_PREF, DEFAULT_FONT_SIZE)!!.toInt()
    private val dialogBoxScale get() = preferences.getString(DIALOG_BOX_SCALE_PREF, language.dialogBoxScale.toString())!!.toFloat()
    private val fontName get() = preferences.getString(FONT_NAME_PREF, language.fontName)!!
    private val disableWordBreak get() = preferences.getBoolean(DISABLE_WORD_BREAK_PREF, language.disableWordBreak)
    private val disableTranslator get() = preferences.getBoolean(DISABLE_TRANSLATOR_PREF, language.disableTranslator)
    private val translateSynopsis get() = preferences.getBoolean(TRANSLATE_SYNOPSIS_PREF, language.translateSynopsis)
    private val customUserAgent get() = preferences.getString(CUSTOM_UA_PREF, "")!!.trim()

    private val settings: Language
        get() = language.copy(
            fontSize = fontSize,
            fontName = fontName,
            dialogBoxScale = dialogBoxScale,
            disableWordBreak = disableWordBreak,
            disableTranslator = disableTranslator,
            translateSynopsis = translateSynopsis,
            disableFontSettings = fontName == DEVICE_FONT,
        )

    private val bingTranslator by lazy { BingTranslator(client) { headers } }
    private val googleTranslator by lazy { GoogleTranslator(client) { headers } }

    private val translator: TranslatorEngine
        get() = when (preferences.getString(TRANSLATOR_PROVIDER_PREF, TRANSLATORS.first())) {
            "Google" -> googleTranslator
            else -> bingTranslator
        }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = connectTimeout(1.minutes)
        .readTimeout(2.minutes)
        .addInterceptor(TranslationInterceptor({ settings }, { translator }))
        .addInterceptor(ComposedImageInterceptor { settings })
        .addInterceptor(::pageInterceptor)
        .rateLimit(3, 2.seconds) { it.host == BingTranslator.HOST || it.host == GoogleTranslator.HOST }
        // CDN images must not queue behind catalogue, reader and OCR requests.
        .rateLimit(2) { it.host != "cdn.manhuarmtl.com" && it.host != PAGE_HOST }

    override fun Headers.Builder.configureHeaders(): Headers.Builder = apply {
        // Origin is a request-specific header, not a default for browser navigation.
        removeAll("Origin")
        customUserAgent.takeIf(String::isNotEmpty)?.let { set("User-Agent", it) }
    }

    // Keep catalogue requests bounded so an unavailable HTTP response does not delay the WebView indefinitely.
    private val catalogueClient by lazy { client.newBuilder().callTimeout(12.seconds).build() }

    // Local equivalent of upstream Fetch.DOCUMENT, without changing the shared extension API.
    private fun documentHeaders(): Headers = headers.newBuilder()
        .removeAll("Origin")
        .removeAll("Referer")
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "fr-FR,fr;q=0.9,en;q=0.8")
        .build()

    // ============================== Popular ===============================

    override suspend fun getPopularManga(page: Int): MangasPage = archive(page, "trending")

    // =============================== Latest ===============================

    override suspend fun getLatestUpdates(page: Int): MangasPage = archive(page, "latest")

    private suspend fun archive(page: Int, sort: String): MangasPage {
        val path = if (page == 1) "/manga/" else "/manga/page/$page/"
        val url = "$baseUrl$path?sort=$sort".toHttpUrl()
        // The site's older archive links use m_orderby instead of sort.
        val alternate = url.newBuilder()
            .removeAllQueryParameters("sort")
            .addQueryParameter("m_orderby", if (sort == "latest") "modified" else sort)
            .build()
        return getCatalogue(url, alternate = alternate)
    }

    // =============================== Search ===============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            addQueryParameter("s", query)
            addQueryParameter("post_type", "wp-manga")
            filters.filterIsInstance<UrlFilter>().forEach { it.addToUrl(this) }
            if (page > 1) addQueryParameter("pg", page.toString())
        }.build()
        return getCatalogue(url, search = true)
    }

    override fun getFilterList(data: JsonElement?) = getFilters()

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val slug = url.pathSegments.takeIf { it.size >= 2 && it[0] == "manga" }?.get(1)?.takeIf(String::isNotEmpty) ?: return null
        val manga = SManga.create().apply { this.url = "/manga/$slug/" }
        return loadSeriesDocument(getMangaUrl(manga)).parseDetails().apply { this.url = manga.url }
    }

    private fun Document.cataloguePage(): MangasPage {
        val entries = CatalogueParser.parse(this, baseUrl)
        return MangasPage(
            entries.map { entry ->
                SManga.create().apply {
                    setUrlWithoutDomain(entry.url)
                    title = entry.title
                    thumbnail_url = entry.imageUrl
                }
            },
            CatalogueParser.hasNext(this),
        )
    }

    private suspend fun getCatalogue(url: HttpUrl, search: Boolean = false, alternate: HttpUrl? = null): MangasPage {
        // Fast path: normal HTTP catalogue, never start a WebView for a valid result.
        for (candidate in listOfNotNull(url, alternate).distinct()) {
            try {
                val response = catalogueClient.get(candidate, documentHeaders(), CacheControl.FORCE_NETWORK, ensureSuccess = false)
                val page = response.use {
                    // Do not repeatedly hit a server that has refused the request.
                    if (it.code == 403) return@use null
                    if (!it.isSuccessful) return@use MangasPage(emptyList(), false)
                    it.asJsoup().cataloguePage()
                }
                if (page == null) break
                if (page.mangas.isNotEmpty()) return page
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed catalogue endpoint can still have a valid alternate layout.
            }
        }

        // Fallback: parse the rendered document in the same normal site WebView.
        // No synthetic results, no second network request if the first document is valid.
        return try {
            runWebView<MangasPage>(timeout = 22.seconds) {
                javaScriptEnabled = true
                domStorageEnabled = true
                blockImages = false
                customUserAgent.takeIf(String::isNotEmpty)?.let { userAgent = it }
                var loaded = false
                var reading = false
                var lastHtml = ""
                var emptySeen = 0

                onPageStarted {
                    loaded = false
                    lastHtml = ""
                    emptySeen = 0
                }
                onPageFinished {
                    loaded = true
                }
                onReceivedError { request, error ->
                    if (request.isForMainFrame) reject(IOException(error.description.toString()))
                }
                poll(750.milliseconds) {
                    if (!loaded || reading) return@poll
                    reading = true
                    evaluateJs(
                        """(function() {
                            return JSON.stringify({
                                url: location.href,
                                status: performance.getEntriesByType("navigation")[0]?.responseStatus || 0,
                                html: document.documentElement ? document.documentElement.outerHTML : ""
                            });
                        })();""",
                    ) { result ->
                        reading = false
                        val snapshot = result.parseAs<String?>() ?: return@evaluateJs
                        val data = JSONObject(snapshot)
                        val currentUrl = data.optString("url")
                        if (!CatalogueParser.isSiteUrl(currentUrl, baseUrl)) return@evaluateJs
                        val html = data.optString("html")
                        if (html.isBlank()) return@evaluateJs
                        if (html == lastHtml && emptySeen == 0) return@evaluateJs
                        lastHtml = html
                        val document = Jsoup.parse(html, currentUrl)
                        val page = document.cataloguePage()
                        if (page.mangas.isNotEmpty()) {
                            resolve(page)
                        } else if (data.optInt("status") == 403 || document.selectFirst("#challenge-form") != null) {
                            reject(IOException("Manhuarm : catalogue refusé (HTTP 403). Vérifiez votre accès dans la WebView."))
                        } else if (search && CatalogueParser.isExplicitlyEmpty(document)) {
                            // Wait for two matching checks so a loading placeholder cannot win.
                            emptySeen++
                            if (emptySeen >= 2) resolve(MangasPage(emptyList(), false))
                        } else {
                            emptySeen = 0
                        }
                    }
                }
                loadUrl(url.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message ?: "Manhuarm : catalogue non reçu. Vérifiez le site dans la WebView puis réessayez.", e)
        }
    }

    // Normal browser navigation for details when the HTTP client cannot read the public page.
    private suspend fun loadSeriesDocument(url: String): Document {
        try {
            val document = catalogueClient.get(url, documentHeaders()).asJsoup()
            if (document.selectFirst("h1.mrm-hero__title") != null) return document
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The page may be available in the user's browser session.
        }

        return runWebView<Document>(timeout = 18.seconds) {
            javaScriptEnabled = true
            domStorageEnabled = true
            blockImages = false
            customUserAgent.takeIf(String::isNotEmpty)?.let { userAgent = it }
            var loaded = false
            var reading = false
            onPageStarted { loaded = false }
            onPageFinished { loaded = true }
            onReceivedError { request, error ->
                if (request.isForMainFrame) reject(IOException("Manhuarm : fiche inaccessible : " + error.description))
            }
            poll(750.milliseconds) {
                if (!loaded || reading) return@poll
                reading = true
                evaluateJs(
                    """JSON.stringify({url:location.href,status:performance.getEntriesByType("navigation")[0]?.responseStatus||0,html:document.documentElement.outerHTML})""",
                ) { result ->
                    reading = false
                    val snapshot = result.parseAs<String?>() ?: return@evaluateJs
                    val data = JSONObject(snapshot)
                    val pageUrl = data.optString("url")
                    if (!CatalogueParser.isSiteUrl(pageUrl, baseUrl)) return@evaluateJs
                    val document = Jsoup.parse(data.optString("html"), pageUrl)
                    if (document.selectFirst("h1.mrm-hero__title") != null) {
                        resolve(document)
                    } else if (data.optInt("status") == 403 || document.selectFirst("#challenge-form") != null) {
                        reject(IOException("Manhuarm : fiche refusée (HTTP 403). Vérifiez la connexion dans la WebView."))
                    }
                }
            }
            loadUrl(url)
        }
    }

    // =============================== Details ==============================

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = documents.get(getMangaUrl(manga)) { loadSeriesDocument(getMangaUrl(manga)) }
        val details = if (fetchDetails) document.parseDetails().apply { url = manga.url } else manga

        val language = settings
        if (fetchDetails && language.translateSynopsis && language.target != language.origin) {
            details.description = details.description?.let { translator.translate(language.origin, language.target, it) }
        }

        val chapterList = if (fetchChapters) {
            document.select("li.wp-manga-chapter").map { element ->
                val link = element.selectFirst("a")!!
                SChapter.create().apply {
                    setUrlWithoutDomain(link.absUrl("href"))
                    name = link.text()
                    date_upload = parseChapterDate(element.selectFirst(".chapter-release-date")?.text())
                }
            }.filter { it.date_upload == 0L || it.date_upload > TRANSLATION_AVAILABILITY }
        } else {
            chapters
        }

        return SMangaUpdate(details, chapterList)
    }

    private fun Document.parseDetails() = SManga.create().apply {
        title = selectFirst("h1.mrm-hero__title")?.text()
            ?: throw IOException("Fiche Manhuarm indisponible. Vérifiez l’accès au site dans la WebView.")
        thumbnail_url = CatalogueParser.bestCover(selectFirst(".mrm-hero__cover img, .summary_image img"))
            ?: selectFirst("meta[property=og:image]")?.absUrl("content")?.takeIf(String::isNotBlank)
        author = select(".author-content a").eachText().joinToString().ifEmpty { null }
        artist = select(".artist-content a").eachText().joinToString().ifEmpty { null }
        genre = buildList {
            addAll(select(".mrm-genres__list a").eachText())
            addAll(select(".tags-content a").eachText())
            summaryContent("Type")?.let(::add)
        }.distinctBy(String::lowercase).joinToString().ifEmpty { null }
        description = buildString {
            selectFirst(".summary__content")?.let { summary ->
                append(summary.select("p").takeIf { it.isNotEmpty() }?.joinToString("\n\n") { it.text() } ?: summary.text())
            }
            selectFirst("#mrm-hero-alt-text")?.text()?.takeIf(String::isNotEmpty)?.let {
                if (isNotEmpty()) append("\n\n")
                append("Alternative names: ", it)
            }
        }.ifEmpty { null }
        status = when (summaryContent("Status")?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "canceled" -> SManga.CANCELLED
            "on hold" -> SManga.ON_HIATUS
            else -> SManga.UNKNOWN
        }
    }

    private fun Document.summaryContent(heading: String): String? = select(".post-content_item")
        .firstOrNull { it.selectFirst(".summary-heading")?.text() == heading }
        ?.selectFirst(".summary-content")?.text()

    private fun parseChapterDate(date: String?): Long {
        val value = date?.lowercase() ?: return 0L
        if (value.endsWith(" ago")) {
            val amount = value.substringBefore(" ").toLongOrNull() ?: return 0L
            val unit = when {
                "min" in value -> ChronoUnit.MINUTES
                "hour" in value -> ChronoUnit.HOURS
                "day" in value -> ChronoUnit.DAYS
                "week" in value -> ChronoUnit.WEEKS
                "month" in value -> ChronoUnit.MONTHS
                "year" in value -> ChronoUnit.YEARS
                else -> ChronoUnit.SECONDS
            }
            return ZonedDateTime.now(ZoneOffset.UTC).minus(amount, unit).toInstant().toEpochMilli()
        }
        return DATE_FORMAT.tryParseDate(date)
    }

    // =============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter)
        // Each explicit chapter open starts a fresh reader session, as upstream does.
        val session = sessionMutex.withLock { openChapter(chapterUrl) }
        val language = settings
        return session.pages.mapIndexed { index, page ->
            val dialogues = session.dialogues[page.token].orEmpty().filter { it.getTextBy(language).isNotBlank() }
            // Off the site's host, so a reopen from pageInterceptor never waits behind the page loads it blocks
            val imageUrl = HttpUrl.Builder()
                .scheme("https")
                .host(PAGE_HOST)
                .fragment(PageFragment(chapterUrl, index, dialogues).toJsonString())
                .build()
            Page(index, imageUrl = imageUrl.toString())
        }
    }

    private class ChapterSession(
        val chapterUrl: String,
        val keys: ReaderKeys,
        val pages: List<ManifestEntryDto>,
        val dialogues: Map<String, List<Dialog>>,
    ) {
        private val openedAt = TimeSource.Monotonic.markNow()
        val isExpired get() = openedAt.elapsedNow() > SESSION_LIFETIME

        fun imageRequest(request: Request, index: Int): Request {
            val page = pages[index]
            return request.newBuilder()
                .url(keys.endpoint)
                .headers(keys.imageHeaders(request.headers, page))
                .post(ImageRequestDto("img", page.ticket).toJsonRequestBody())
                .header("Referer", chapterUrl)
                .header("Origin", chapterUrl.toHttpUrl().let { "${it.scheme}://${it.host}" })
                .header("Accept", "*/*")
                .build()
        }

        fun image(response: Response, index: Int): Response {
            if (!response.isSuccessful) return response
            val image = keys.decryptImage(response.body.bytes(), pages[index])
            val type = image.imageType() ?: throw IOException("Image Manhuarm invalide.")
            return response.newBuilder()
                .body(image.asResponseBody(type.toMediaType(), image.size))
                .build()
        }
    }

    private val sessionMutex = Mutex()
    private val chapterSessions = LruCache<String, ChapterSession>(3)

    // Caller holds sessionMutex
    private suspend fun openChapter(chapterUrl: String): ChapterSession {
        // The reader's parameters in the page are single-use
        val document = client.get(chapterUrl, documentHeaders(), CacheControl.FORCE_NETWORK, ensureSuccess = false).use { response ->
            if (!response.isSuccessful) throw IOException("Manhuarm : ouverture du chapitre refusée (HTTP ${response.code}).")
            response.asJsoup()
        }
        val keys = ReaderKeys.from(document)
        val data = client.post(
            keys.endpoint,
            keys.initHeaders(headers).newBuilder()
                .set("Referer", chapterUrl)
                .set("Origin", chapterUrl.toHttpUrl().let { "${it.scheme}://${it.host}" })
                .set("Accept", "*/*")
                .build(),
            keys.initRequest.toJsonRequestBody(),
            ensureSuccess = false,
        ).use { response ->
            if (!response.isSuccessful) throw IOException("Manhuarm : initialisation du lecteur refusée (HTTP ${response.code}).")
            response.parseAs<SealedDto>()
        }
            .let(keys::decryptInit)
        check(data.pages.isNotEmpty()) { "Manhuarm : aucune page disponible." }
        val offset = keys.boxOffset
        val session = ChapterSession(
            chapterUrl = chapterUrl,
            keys = keys,
            pages = data.pages.sortedBy { it.index },
            dialogues = data.ocr.associate { page -> page.token to page.boxes.map { it.toDialog(offset) } },
        )
        chapterSessions.put(chapterUrl, session)
        return session
    }

    // The chapter's live session for pageInterceptor, reopened when expired or rejected
    private suspend fun chapterSession(chapterUrl: String, rejected: ChapterSession? = null): ChapterSession = sessionMutex.withLock {
        chapterSessions[chapterUrl]?.takeIf { it !== rejected && !it.isExpired } ?: openChapter(chapterUrl)
    }

    // Page image: the page's ticket posted with the chapter's keys, decrypted and unshuffled
    private fun pageInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != PAGE_HOST) return chain.proceed(request)
        return try {
            val page = request.url.pageFragment() ?: throw IOException("Page Manhuarm invalide.")
            val session = runBlocking { chapterSession(page.chapter) }
            val response = chain.proceed(session.imageRequest(request, page.index))
            if (response.code != 403) return session.image(response, page.index)
            response.close()
            val reopened = runBlocking { chapterSession(page.chapter, rejected = session) }
            reopened.image(chain.proceed(reopened.imageRequest(request, page.index)), page.index)
        } catch (e: Exception) {
            throw e as? IOException ?: IOException(e.message, e)
        }
    }

    // =============================== Utils ================================

    // ============================= Preferences ============================

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val language = language
        val i18n = Intl(
            language = language.lang,
            baseLanguage = "en",
            availableLanguages = setOf("en", "es", "fr", "id", "it", "pt-BR"),
            classLoader = this::class.java.classLoader!!,
            createMessageFileName = { createDefaultMessageFileName("manhuarm_$it") },
        )

        // Some libreoffice font sizes
        val sizes = arrayOf(
            "12", "13", "14",
            "15", "16", "18",
            "20", "21", "22",
            "24", "26", "28",
            "32", "36", "40",
            "42", "44", "48",
            "54", "60", "72",
            "80", "88", "96",
        )

        val scale = (0..10).map { 1f + it / 10f }

        val fonts = arrayOf(
            i18n["font_name_device_title"] to DEVICE_FONT,
            "Anime Ace" to "animeace2_regular",
            "Comic Neue" to "comic_neue_bold",
            "Coming Soon" to "coming_soon_regular",
        )

        fun ListPreference.toastOnChange(message: (String) -> String) {
            setOnPreferenceChangeListener { _, newValue ->
                val entry = entries[findIndexOfValue(newValue as String)] as String
                Toast.makeText(screen.context, message(entry), Toast.LENGTH_LONG).show()
                true
            }
        }

        ListPreference(screen.context).apply {
            key = FONT_SIZE_PREF
            title = i18n["font_size_title"]
            entries = sizes.map {
                "${it}pt" + if (it == DEFAULT_FONT_SIZE) " - ${i18n["default_font_size"]}" else ""
            }.toTypedArray()
            entryValues = sizes
            summary = "${i18n["font_size_summary"]}\n\t* %s"
            setDefaultValue(DEFAULT_FONT_SIZE)
            toastOnChange { i18n["font_size_message"].format(it) }
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = DIALOG_BOX_SCALE_PREF
            title = i18n["dialog_box_scale_title"]
            entries = scale.map {
                "${it}x" + if (it == 1f) " - ${i18n["dialog_box_scale_default"]}" else ""
            }.toTypedArray()
            entryValues = scale.map(Float::toString).toTypedArray()
            summary = "${i18n["dialog_box_scale_summary"]}\n\t* %s"
            setDefaultValue(language.dialogBoxScale.toString())
            toastOnChange { i18n["dialog_box_scale_message"].format(it) }
        }.also(screen::addPreference)

        if (!language.disableFontSettings) {
            ListPreference(screen.context).apply {
                key = FONT_NAME_PREF
                title = i18n["font_name_title"]
                entries = fonts.map {
                    it.first + if (it.second == language.fontName) " - ${i18n["default_font_name"]}" else ""
                }.toTypedArray()
                entryValues = fonts.map { it.second }.toTypedArray()
                summary = "${i18n["font_name_summary"]}\n\t* %s"
                setDefaultValue(language.fontName)
                toastOnChange { i18n["font_name_message"].format(it) }
            }.also(screen::addPreference)
        }

        SwitchPreferenceCompat(screen.context).apply {
            key = DISABLE_WORD_BREAK_PREF
            title = "⚠ ${i18n["disable_word_break_title"]}"
            summary = i18n["disable_word_break_summary"]
            setDefaultValue(language.disableWordBreak)
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = CUSTOM_UA_PREF
            title = i18n["custom_user_agent_title"]
            summary = i18n["custom_user_agent_message"]
            setDefaultValue("")
        }.also(screen::addPreference)

        if (language.target == language.origin) {
            return
        }

        if (language.supportNativeTranslation) {
            SwitchPreferenceCompat(screen.context).apply {
                key = DISABLE_TRANSLATOR_PREF
                title = "⚠ ${i18n["disable_translator_title"]}"
                summary = i18n["disable_translator_summary"]
                setDefaultValue(language.disableTranslator)
            }.also(screen::addPreference)
        }

        SwitchPreferenceCompat(screen.context).apply {
            key = TRANSLATE_SYNOPSIS_PREF
            title = i18n["translate_synopsis_title"]
            summary = i18n["translate_synopsis_summary"]
            setDefaultValue(language.translateSynopsis)
        }.also(screen::addPreference)

        if (!disableTranslator || translateSynopsis) {
            ListPreference(screen.context).apply {
                key = TRANSLATOR_PROVIDER_PREF
                title = i18n["translate_dialog_box_title"]
                entries = TRANSLATORS
                entryValues = TRANSLATORS
                summary = "${i18n["translate_dialog_box_summary"]}\n\t* %s"
                setDefaultValue(TRANSLATORS.first())
                toastOnChange { "${i18n["translate_dialog_box_toast"]} '$it'" }
            }.also(screen::addPreference)
        }
    }

    companion object {
        private const val PAGE_HOST = "manhuarm.invalid"
        private val SESSION_LIFETIME = 14.minutes

        private val DATE_FORMAT = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)

        // Machine translations are only available for chapters released after 2025-09-09
        private const val TRANSLATION_AVAILABILITY = 1757376000000L

        private val TRANSLATORS = arrayOf("Bing", "Google")

        const val DEVICE_FONT = "device:"
        private const val FONT_SIZE_PREF = "fontSizePref"
        private const val FONT_NAME_PREF = "fontNamePref"
        private const val DIALOG_BOX_SCALE_PREF = "dialogBoxScalePref"
        private const val DISABLE_WORD_BREAK_PREF = "disableWordBreakPref"
        private const val DISABLE_TRANSLATOR_PREF = "disableTranslatorPref"
        private const val TRANSLATE_SYNOPSIS_PREF = "translateSynopsisPref"
        private const val TRANSLATOR_PROVIDER_PREF = "translatorProviderPref"
        private const val CUSTOM_UA_PREF = "customUserAgentPref"
        private const val DEFAULT_FONT_SIZE = "28"
    }
}

private val JPEG_MAGIC = "ffd8ff".decodeHex()
private val PNG_MAGIC = "89504e47".decodeHex()
private val GIF_MAGIC = "GIF8".encodeUtf8()
private val RIFF_MAGIC = "RIFF".encodeUtf8()
private val WEBP_MAGIC = "WEBP".encodeUtf8()
private val AVIF_MAGIC = "ftypavif".encodeUtf8()

private fun Buffer.imageType(): String? = when {
    rangeEquals(0, JPEG_MAGIC) -> "image/jpeg"
    rangeEquals(0, PNG_MAGIC) -> "image/png"
    rangeEquals(0, GIF_MAGIC) -> "image/gif"
    rangeEquals(0, RIFF_MAGIC) && rangeEquals(8, WEBP_MAGIC) -> "image/webp"
    rangeEquals(4, AVIF_MAGIC) -> "image/avif"
    else -> null
}
