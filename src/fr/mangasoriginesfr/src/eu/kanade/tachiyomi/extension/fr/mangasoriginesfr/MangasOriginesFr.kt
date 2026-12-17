package eu.kanade.tachiyomi.extension.fr.mangasoriginesfr

import eu.kanade.tachiyomi.multisrc.origines.ChapterMaxFilter
import eu.kanade.tachiyomi.multisrc.origines.ChapterMinFilter
import eu.kanade.tachiyomi.multisrc.origines.GenreFilter
import eu.kanade.tachiyomi.multisrc.origines.OriginFilter
import eu.kanade.tachiyomi.multisrc.origines.Origines
import eu.kanade.tachiyomi.multisrc.origines.RatingFilter
import eu.kanade.tachiyomi.multisrc.origines.SortFilter
import eu.kanade.tachiyomi.multisrc.origines.StatusFilter
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import org.jsoup.Jsoup
import java.text.Normalizer

@Source
abstract class MangasOriginesFr : Origines() {

    override val mangaPath = "manga"

    override val legacyMangaPaths = setOf("catalogues", "oeuvre")

    override val origins = listOf(
        "Manhwa" to "manhwa",
        "Manhua" to "manhua",
        "Manga" to "manga",
    )

    private fun cover(path: String, prefix: String = "$baseUrl/i/w/") = when {
        path.startsWith("http") -> path
        path.startsWith("/") -> baseUrl + path
        path.isBlank() -> ""
        else -> prefix + path
    }

    private val accents = Regex("\\p{M}+")

    private fun String.folded() = Normalizer.normalize(lowercase(), Normalizer.Form.NFD).replace(accents, "")

    private fun JsonArray.field(index: Int) = get(index).jsonPrimitive.content

    private fun JsonObject.field(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()

    @Volatile
    private var cache: Pair<Long, JsonObject>? = null

    private suspend fun catalogue(): JsonObject {
        val now = System.nanoTime()
        cache?.let { (time, data) -> if (now - time < 300_000_000_000L) return data }
        return client.get("$baseUrl/wp/oeuvres").parseAs<JsonObject>().also { cache = now to it }
    }

    override suspend fun getPopularManga(page: Int) = listSeries(page, "populaire")

    override suspend fun getLatestUpdates(page: Int) = listSeries(page, "recents")

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList) = listSeries(
        page,
        filters.firstInstanceOrNull<SortFilter>()?.selected ?: "recents",
        query,
        filters,
    )

    private suspend fun listSeries(page: Int, sort: String, query: String = "", filters: FilterList = FilterList()): MangasPage {
        val data = catalogue()
        val types = data.getValue("types").jsonArray
        val tags = data.getValue("genres").jsonArray.map { it.jsonArray.field(1) }
        val wanted = filters.firstInstanceOrNull<GenreFilter>()?.checked.orEmpty().map(tags::indexOf)
        val formats = filters.firstInstanceOrNull<OriginFilter>()?.checked.orEmpty()
        val min = filters.firstInstanceOrNull<ChapterMinFilter>()?.value?.toIntOrNull() ?: 0
        val max = filters.firstInstanceOrNull<ChapterMaxFilter>()?.value?.toIntOrNull() ?: 0
        val rating = filters.firstInstanceOrNull<RatingFilter>()?.selected?.toDoubleOrNull() ?: 0.0
        val status = filters.firstInstanceOrNull<StatusFilter>()?.selected
        val term = query.trim().folded()

        // The site distributes the complete catalogue as compact positional rows.
        val rows = data.getValue("s").jsonArray.map { it.jsonArray }.filter { row ->
            // The catalogue uses -1 for unclassified series. Keep them visible without a type filter.
            val type = types.getOrNull(row.field(5).toInt())?.jsonPrimitive?.content.orEmpty()
            val count = row.field(11).toInt()
            val finished = row.field(10) == "1"
            type != "webnovel" && (formats.isEmpty() || type in formats) &&
                count > 0 && count >= min && (max == 0 || count <= max) &&
                row.field(9).toDouble() >= rating &&
                (status != "termine" || finished) && (status != "en-cours" || !finished) &&
                (term.isEmpty() || term in row.field(1).folded() || term in row.field(13).folded() || term in row.field(2)) &&
                wanted.all { tag -> row[6].jsonArray.any { it.jsonPrimitive.content.toInt() == tag } }
        }
        val sorted = when (sort) {
            "az" -> rows.sortedBy { it.field(1).lowercase() }
            "notes" -> rows.sortedByDescending { it.field(9).toDouble() }
            "populaire" -> rows.sortedByDescending { it.field(8).toLong() }
            else -> rows.sortedByDescending { it.field(12).toLong() }
        }
        val items = sorted.drop((page - 1) * 50).take(50).map { row ->
            SManga.create().apply {
                url = row.field(2)
                title = row.field(1)
                thumbnail_url = cover(row.field(3), data.field("base"))
            }
        }
        return MangasPage(items, sorted.size > page * 50)
    }

    // Keep Mihon's stored URLs stable when the site changes a numeric prefix.
    private val numericPrefix = Regex("^[0-9]{1,6}-")

    private suspend fun requestSeries(slug: String, address: (String) -> String): Response {
        try {
            return client.get(address(slug))
        } catch (error: HttpException) {
            if (error.code != 404) throw error
            val key = slug.replaceFirst(numericPrefix, "")
            val replacement = catalogue().getValue("s").jsonArray.asSequence()
                .map { it.jsonArray.field(2) }
                .singleOrNull { it.replaceFirst(numericPrefix, "") == key }
                ?.takeUnless { it == slug } ?: throw error
            return client.get(address(replacement))
        }
    }

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = getMangaUrl(manga).trimEnd('/').substringAfterLast('/')
        val data = requestSeries(slug) { "$baseUrl/wp/serie/$it" }.parseAs<JsonObject>()
        if (fetchDetails) {
            manga.title = data.getValue("t").jsonPrimitive.content
            manga.thumbnail_url = cover(data.field("couv"))
            manga.description = Jsoup.parseBodyFragment(data.field("synopsis")).text()
            manga.author = data["auteurs"]?.jsonArray?.joinToString { it.jsonPrimitive.content }
            manga.artist = data["artistes"]?.jsonArray?.joinToString { it.jsonPrimitive.content }
            manga.genre = data["genres"]?.jsonArray?.joinToString { it.jsonObject.field("nom") }
            manga.status = when (data.field("statut")) {
                "on-going", "ongoing" -> SManga.ONGOING
                "end", "completed", "termine" -> SManga.COMPLETED
                else -> SManga.UNKNOWN
            }
        }
        if (!fetchChapters) return SMangaUpdate(manga, chapters)
        val list = data.getValue("chapitres").jsonArray.map { item ->
            val entry = item.jsonObject
            SChapter.create().apply {
                url = "$slug/${entry.getValue("slug").jsonPrimitive.content}"
                name = listOf(entry.field("nom"), entry.field("ext")).filter { it.isNotBlank() }.joinToString(" ")
                date_upload = (entry.field("date").toLongOrNull() ?: 0L) * 1000L
            }
        }.distinctBy { it.url }
        return SMangaUpdate(manga, list)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val slug = url.removePrefix("$baseUrl/$mangaPath/").substringBefore('/')
        val document = requestSeries(slug) { url.replaceFirst("/$mangaPath/$slug/", "/$mangaPath/$it/") }.asJsoup()
        return document.select("img[data-k]").map { image ->
            image.absUrl("data-u").ifBlank { image.absUrl("src") }
        }.filter { it.startsWith("https://") || it.startsWith("http://") }
            .distinct()
            .mapIndexed { index, image -> Page(index, document.location(), image) }
    }

    override val genres = listOf(
        "Action" to "action",
        "Adventure" to "adventure",
        "Amitié" to "amitie",
        "Amour" to "amour",
        "Art Martiaux" to "art-martiaux",
        "Aventure" to "aventure",
        "BL" to "bl",
        "Combat" to "combat",
        "Comedy" to "comedy",
        "Comédie" to "comedie",
        "Dark Fantasy" to "dark-fantasy",
        "Drama" to "drama",
        "Drame" to "drame",
        "Dystopie" to "dystopie",
        "Démon" to "demon",
        "Ecchi" to "ecchi",
        "Erotique" to "erotique",
        "Fantastique" to "fantastique",
        "Fantasy" to "fantasy",
        "Guerre" to "guerre",
        "Harem" to "harem",
        "Historique" to "historique",
        "Horreur" to "horreur",
        "Isekai" to "isekai",
        "Jeu" to "jeu",
        "Josei" to "josei",
        "Magie" to "magie",
        "Malédiction" to "malediction",
        "Mature" to "mature",
        "Moderne" to "moderne",
        "Mort" to "mort",
        "Murim" to "murim",
        "Musique" to "musique",
        "Mystère" to "mystere",
        "Novel" to "novel",
        "Post-Apo" to "post-apo",
        "Prison" to "prison",
        "Psychologique" to "psychologique",
        "Religion" to "religion",
        "Returner" to "returner",
        "Romance" to "romance",
        "Régression" to "regression",
        "Réincarnation" to "reincarnation",
        "School life" to "school-life",
        "Sci-fi" to "sci-fi",
        "Seinen" to "seinen",
        "Shojo" to "shojo",
        "Shonen" to "shonen",
        "Slice of Life" to "slice-of-life",
        "Société" to "societe",
        "Sorcellerie" to "sorcellerie",
        "Sport" to "sport",
        "Steampunk" to "steampunk",
        "Supernaturel" to "supernaturel",
        "Surnaturel" to "surnaturel",
        "Tragédie" to "tragedie",
        "Vengeance" to "vengeance",
        "Webcomic" to "webcomic",
        "Yuri" to "yuri",
        "École" to "ecole",
    )
}
