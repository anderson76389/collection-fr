package eu.kanade.tachiyomi.extension.fr.scanmanga

import kotlinx.serialization.Serializable

@Serializable
class Page(
    val f: String, // filename
    val e: String, // extension
)

@Serializable
class UrlPayload(
    private val dN: String,
    private val s: String,
    private val v: String,
    private val c: String,
    private val p: Map<String, Page>,
) {
    fun generateImageUrls(): List<String> {
        val baseUrl = "https://$dN/$s/$v/$c"
        return p.entries
            .mapNotNull { (key, page) ->
                key.toIntOrNull()?.let { pageIndex ->
                    pageIndex to "$baseUrl/${page.f}.${page.e}"
                }
            }
            .sortedBy { it.first }
            .map { it.second }
    }
}

@Serializable
class MangaSearchDto(
    val title: List<MangaItemDto>?,
)

@Serializable
class MangaItemDto(
    val nom_match: String,
    val url: String,
    val image: String,
)
