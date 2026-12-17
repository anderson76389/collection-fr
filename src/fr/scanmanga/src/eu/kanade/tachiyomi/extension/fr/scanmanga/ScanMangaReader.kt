package eu.kanade.tachiyomi.extension.fr.scanmanga

import android.os.Looper
import keiyoushi.utils.WebViewTimeoutException
import keiyoushi.utils.parseAs
import keiyoushi.utils.runWebView
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The site's reader creates the page-list request in JavaScript. Keep the
 * chapter navigation and API request in their respective browser origins,
 * then return the page list to Mihon's native image reader.
 *
 * The site's current reader flow is also documented in the upstream Scan-Manga
 * source (keiyoushi/extensions-source). No shared WebView changes are needed.
 */
internal object ScanMangaReader {
    class ChallengeRequired : Exception("Cloudflare demande une vérification dans la WebView.")

    private class ChapterNotFound(val url: String) : IOException("Scan-Manga : page du chapitre HTTP 404 ($url).")

    data class CapturedResponse(val body: String, val chapterUrl: String)

    private data class ReaderCall(val url: String, val body: String, val headers: JSONObject, val chapterUrl: String)

    private val readerSlot = Semaphore(1)

    fun capture(chapterUrl: String, chapterId: Int, userAgent: String): CapturedResponse {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Le lecteur Scan-Manga ne doit pas bloquer le fil principal Android."
        }
        if (!readerSlot.tryAcquire(3, TimeUnit.SECONDS)) throw IOException("Scan-Manga : un autre chapitre est en cours de chargement.")
        return try {
            runBlocking {
                val deadline = System.nanoTime() + 35.seconds.inWholeNanoseconds
                val call = try {
                    captureCall(chapterUrl, chapterId, userAgent, 35.seconds)
                } catch (e: ChapterNotFound) {
                    val alternate = ScanMangaChapterUrls.alternateChapterUrl(chapterUrl) ?: throw e
                    if (e.url.toHttpUrlOrNull()?.host == alternate.toHttpUrl().host) throw e
                    val remaining = (deadline - System.nanoTime()).nanoseconds
                    if (remaining <= Duration.ZERO) throw e
                    captureCall(alternate, chapterId, userAgent, remaining)
                }
                CapturedResponse(requestPages(call, userAgent), call.chapterUrl)
            }
        } finally {
            readerSlot.release()
        }
    }

    private suspend fun captureCall(
        chapterUrl: String,
        chapterId: Int,
        userAgent: String,
        timeout: Duration,
    ): ReaderCall {
        val domain = chapterUrl.toHttpUrl().topPrivateDomain() ?: throw IOException("Domaine Scan-Manga invalide.")
        val expectedHost = "bqj.$domain"
        val expectedPath = "/lel/$chapterId.json"
        val hook = """
            (function () {
                if (window.__collectionFrReaderObserver) return;
                window.__collectionFrReaderObserver = true;
                const original = window.fetch;
                if (!original) return;
                window.fetch = function(input, init) {
                    let request;
                    try {
                        request = new Request(input, init);
                        const url = new URL(request.url);
                        if (request.method !== "POST" || url.protocol !== "https:" ||
                            url.host !== "$expectedHost" || url.pathname !== "$expectedPath") {
                            return original.apply(this, arguments);
                        }
                    } catch (_) {
                        return original.apply(this, arguments);
                    }
                    // Capture before the cross-origin preflight. There is only one
                    // page-list request: it is issued by the API-origin WebView.
                    request.text().then(function(body) {
                        window.__collectionFrReaderCall = {
                            url: request.url, body: body,
                            headers: Object.fromEntries(request.headers)
                        };
                    }).catch(function() {
                        window.__collectionFrReaderCaptureFailed = true;
                    });
                    return new Promise(function() {});
                };
            })();
        """.trimIndent()

        var lastState = "navigation"
        return try {
            runWebView<ReaderCall>(timeout = timeout) {
                javaScriptEnabled = true
                domStorageEnabled = true
                blockImages = true
                if (this.userAgent != userAgent) this.userAgent = userAgent
                val origins = setOf("https://$domain", "https://*.$domain")
                injectAtDocumentStart(hook, origins)
                onPageFinished { evaluateJs(hook) }
                onReceivedError { request, error ->
                    if (request.isForMainFrame) reject(IOException("Scan-Manga : " + error.description))
                }
                var reading = false
                poll(500.milliseconds) {
                    if (reading) return@poll
                    reading = true
                    evaluateJs(
                        """(function() {
                            const button = [...document.querySelectorAll('.oui-avertissement-btn')]
                                .find(b => b.offsetParent !== null);
                            return JSON.stringify({
                                url: location.href,
                                ready: document.readyState,
                                status: performance.getEntriesByType('navigation')[0]?.responseStatus || 0,
                                challenge: !!window._cf_chl_opt || !!document.querySelector('#challenge-form'),
                                warning: !!button,
                                failed: !!window.__collectionFrReaderCaptureFailed,
                                call: window.__collectionFrReaderCall || null
                            });
                        })();""",
                    ) { result ->
                        reading = false
                        val snapshot = result.parseAs<String?>() ?: return@evaluateJs
                        val data = JSONObject(snapshot)
                        val currentUrl = data.optString("url").toHttpUrlOrNull() ?: return@evaluateJs
                        if (currentUrl.topPrivateDomain() != domain) return@evaluateJs
                        lastState = data.optString("ready")
                        if (data.optBoolean("challenge") || data.optInt("status") == 403) {
                            reject(ChallengeRequired())
                            return@evaluateJs
                        }
                        if (data.optInt("status") == 404) {
                            reject(ChapterNotFound(currentUrl.toString()))
                            return@evaluateJs
                        }
                        if (data.optInt("status") >= 400) {
                            reject(IOException("Scan-Manga : page du chapitre HTTP " + data.optInt("status")))
                            return@evaluateJs
                        }
                        if (data.optBoolean("warning")) {
                            reject(IOException("Scan-Manga : confirmez l'avertissement dans la WebView du chapitre puis réessayez."))
                            return@evaluateJs
                        }
                        if (data.optBoolean("failed")) {
                            reject(IOException("Scan-Manga : impossible de lire la requête du lecteur."))
                            return@evaluateJs
                        }
                        val call = data.optJSONObject("call") ?: return@evaluateJs
                        val url = call.optString("url").toHttpUrlOrNull() ?: return@evaluateJs
                        if (url.scheme != "https" || url.host != expectedHost || url.port != 443 ||
                            url.encodedPath != expectedPath || url.username.isNotEmpty() || url.password.isNotEmpty()
                        ) {
                            reject(IOException("Scan-Manga : adresse de l'API du lecteur inattendue."))
                            return@evaluateJs
                        }
                        if (ScanMangaChapterUrls.chapterId(currentUrl.toString()) != chapterId) return@evaluateJs
                        val body = call.optString("body")
                        if (body.isBlank() || body.length > 65536) {
                            reject(IOException("Scan-Manga : requête du lecteur vide ou invalide."))
                            return@evaluateJs
                        }
                        val originalHeaders = call.optJSONObject("headers") ?: JSONObject()
                        val requestHeaders = JSONObject()
                        for (name in listOf("accept", "content-type", "source", "token")) {
                            if (originalHeaders.has(name)) requestHeaders.put(name, originalHeaders.optString(name))
                        }
                        resolve(ReaderCall(url.toString(), body, requestHeaders, currentUrl.toString()))
                    }
                }
                // Apply the navigation header only to this chapter, never to the
                // application's shared WebView profile or unrelated sources.
                loadUrl(chapterUrl, mapOf("X-Requested-With" to ""))
            }
        } catch (e: WebViewTimeoutException) {
            throw IOException("Scan-Manga : aucune requête du lecteur ($lastState). Vérifiez l'accès dans la WebView.", e)
        }
    }

    private suspend fun requestPages(call: ReaderCall, userAgent: String): String {
        val apiUrl = call.url.toHttpUrl()
        val apiOrigin = "https://${apiUrl.host}"
        val payload = JSONObject()
            .put("url", call.url)
            .put("headers", call.headers)
            .put("body", call.body)
            .toString()
        val script = """
            (function(call) {
                if (location.origin !== "$apiOrigin") return;
                if (document.readyState === "loading" || window.__collectionFrApiStarted) return;
                if (window._cf_chl_opt || document.querySelector('#challenge-form')) {
                    window.__collectionFrApiReply = {challenge: true};
                    return;
                }
                window.__collectionFrApiStarted = true;
                fetch(call.url, {
                    method: "POST",
                    mode: "same-origin",
                    redirect: "error",
                    credentials: "omit",
                    headers: Object.assign({}, call.headers, {"X-Requested-With": "XMLHttpRequest"}),
                    body: call.body
                }).then(function(response) {
                    return response.text().then(function(body) {
                        return {status: response.status, body: body};
                    });
                }).catch(function() {
                    return {status: 0, body: ""};
                }).then(function(reply) {
                    window.__collectionFrApiReply = reply;
                });
            })($payload);
        """.trimIndent()

        return try {
            runWebView<String>(timeout = 25.seconds) {
                javaScriptEnabled = true
                domStorageEnabled = true
                blockImages = true
                if (this.userAgent != userAgent) this.userAgent = userAgent
                onReceivedError { request, error ->
                    if (request.isForMainFrame) reject(IOException("Scan-Manga : API du lecteur : " + error.description))
                }
                onPageFinished { evaluateJs(script) }
                var reading = false
                poll(500.milliseconds) {
                    if (reading) return@poll
                    reading = true
                    evaluateJs(
                        """(function() {
                            if (location.origin !== "$apiOrigin") return null;
                            return JSON.stringify(window.__collectionFrApiReply || null);
                        })();""",
                    ) { result ->
                        reading = false
                        val snapshot = result.parseAs<String?>() ?: return@evaluateJs
                        if (snapshot == "null") return@evaluateJs
                        val data = JSONObject(snapshot)
                        if (data.optBoolean("challenge") || data.optInt("status") == 403) {
                            reject(ChallengeRequired())
                            return@evaluateJs
                        }
                        val status = data.optInt("status")
                        val body = data.optString("body")
                        if (status == 200 && body.isNotBlank()) {
                            resolve(body)
                        } else {
                            reject(IOException("Scan-Manga : API du lecteur HTTP $status" + if (body.isBlank()) " vide." else "."))
                        }
                    }
                }
                // The public API origin can have an HTTP 403 root document;
                // do not confuse it with a Cloudflare challenge on the POST.
                loadUrl("$apiOrigin/")
            }
        } catch (e: WebViewTimeoutException) {
            throw IOException("Scan-Manga : délai dépassé lors de la récupération des pages.", e)
        }
    }
}
