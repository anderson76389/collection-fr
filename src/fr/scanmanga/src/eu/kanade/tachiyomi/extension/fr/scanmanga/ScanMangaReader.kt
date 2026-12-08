package eu.kanade.tachiyomi.extension.fr.scanmanga

import android.os.Looper
import android.util.Log
import keiyoushi.utils.NativeWebViewApi
import keiyoushi.utils.WebViewTimeoutException
import keiyoushi.utils.parseAs
import keiyoushi.utils.runWebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
 * Keep the site's chapter navigation and its page-list request separate.
 * Adapted from the public Scan-Manga reader compatibility change in
 * keiyoushi/extensions-source#20985; all implementation lives in this extension.
 * A challenge, access refusal or age warning must be handled by the user/site.
 */
internal object ScanMangaReader {
    class ChallengeRequired : Exception("Cloudflare demande une vérification dans la WebView.")

    private class ChapterNotFound(val url: String) : IOException("Scan-Manga : page du chapitre HTTP 404 ($url).")

    data class CapturedResponse(val body: String, val chapterUrl: String)

    private data class ReaderCall(val url: String, val headers: JSONObject, val body: String, val chapterUrl: String)

    private const val TAG = "CollectionFrScanManga"
    private val readerSlot = Semaphore(1)

    fun capture(chapterUrl: String, chapterId: Int, userAgent: String): CapturedResponse {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (!readerSlot.tryAcquire(3, TimeUnit.SECONDS)) throw IOException("Scan-Manga : un autre chapitre est en cours de chargement.")
        return try {
            runBlocking {
                val deadline = System.nanoTime() + 30.seconds.inWholeNanoseconds
                val call = try {
                    captureCall(chapterUrl, chapterId, userAgent, 30.seconds)
                } catch (e: ChapterNotFound) {
                    val alternate = ScanMangaChapterUrls.alternateChapterUrl(chapterUrl) ?: throw e
                    if (e.url.toHttpUrlOrNull()?.host == alternate.toHttpUrl().host) throw e
                    val remaining = (deadline - System.nanoTime()).nanoseconds
                    if (remaining <= Duration.ZERO) throw e
                    captureCall(alternate, chapterId, userAgent, remaining)
                }
                CapturedResponse(sendCall(call, chapterId, userAgent), call.chapterUrl)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Reader failed: " + e.javaClass.simpleName + ": " + e.message)
            throw e
        } finally {
            readerSlot.release()
        }
    }

    @OptIn(NativeWebViewApi::class)
    private suspend fun captureCall(
        chapterUrl: String,
        chapterId: Int,
        userAgent: String,
        timeout: Duration,
    ): ReaderCall {
        val domain = chapterUrl.toHttpUrl().topPrivateDomain()
        check(domain == "scan-manga.com")
        val expectedHost = "bqj.$domain"
        val expectedPath = "/lel/$chapterId.json"
        val hook = """
            (function () {
                if (window.__collectionFrReaderObserver) return;
                window.__collectionFrReaderObserver = true;
                const original = window.fetch;
                if (!original) return;
                window.fetch = function(input, init) {
                    let url;
                    try {
                        url = new URL(String((input && input.url) || input), location.href);
                    } catch (_) {
                        return original.apply(this, arguments);
                    }
                    const method = String((init && init.method) || (input && input.method) || "GET").toUpperCase();
                    if (url.protocol !== "https:" || url.host !== "$expectedHost" ||
                        url.pathname !== "$expectedPath" || method !== "POST") {
                        return original.apply(this, arguments);
                    }
                    const request = new Request(input, init);
                    // Capture the normal request before it is sent, not a replay of a refusal.
                    request.text().then(function(body) {
                        const headers = {};
                        ["accept", "content-type", "source", "token", "x-requested-with"].forEach(function(name) {
                            if (request.headers.has(name)) headers[name] = request.headers.get(name);
                        });
                        window.__collectionFrReaderCall = {url: request.url, headers: headers, body: body};
                    }).catch(function() {
                        window.__collectionFrReaderCaptureFailed = true;
                    });
                    return new Promise(function() {});
                };
            })();
        """.trimIndent()
        var lastState = "navigation"
        var restoreHeaders: (() -> Unit)? = null
        return try {
            runWebView<ReaderCall>(timeout = timeout) {
                javaScriptEnabled = true
                domStorageEnabled = true
                blockImages = false
                if (this.userAgent != userAgent) this.userAgent = userAgent
                val origins = setOf("https://$domain", "https://*.$domain")
                withNativeWebView { view ->
                    restoreHeaders = runCatching { ScanMangaWebViewCompat.configure(view, domain) }
                        .onFailure { Log.w(TAG, "WebView compatibility unavailable", it) }
                        .getOrNull()
                    Log.i(TAG, "Chapter WebView compatibility configured: " + (restoreHeaders != null))
                }
                runCatching { injectAtDocumentStart(hook, origins) }
                    .onFailure { onPageStarted { evaluateJs(hook) } }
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
                        val status = data.optInt("status")
                        if (data.optBoolean("challenge") || status == 403) {
                            reject(ChallengeRequired())
                            return@evaluateJs
                        }
                        if (status == 404) {
                            reject(ChapterNotFound(currentUrl.toString()))
                            return@evaluateJs
                        }
                        if (status >= 400) {
                            reject(IOException("Scan-Manga : page du chapitre HTTP $status."))
                            return@evaluateJs
                        }
                        if (data.optBoolean("warning")) {
                            reject(IOException("Scan-Manga : confirmez l'avertissement dans la WebView du chapitre puis réessayez."))
                            return@evaluateJs
                        }
                        if (data.optBoolean("failed")) {
                            reject(IOException("Scan-Manga : requête du lecteur illisible."))
                            return@evaluateJs
                        }
                        val call = data.optJSONObject("call") ?: return@evaluateJs
                        val url = call.optString("url")
                        val body = call.optString("body")
                        if (!ScanMangaChapterUrls.isReaderEndpoint(url, chapterId) ||
                            ScanMangaChapterUrls.chapterId(currentUrl.toString()) != chapterId ||
                            body.isBlank() || body.length > 65536
                        ) {
                            reject(IOException("Scan-Manga : requête du lecteur invalide."))
                            return@evaluateJs
                        }
                        val headers = JSONObject()
                        val original = call.optJSONObject("headers") ?: JSONObject()
                        for (name in listOf("accept", "content-type", "source", "token", "x-requested-with")) {
                            if (original.has(name)) headers.put(name, original.getString(name))
                        }
                        Log.i(TAG, "Chapter navigation succeeded; page-list request captured")
                        resolve(ReaderCall(url, headers, body, currentUrl.toString()))
                    }
                }
                Log.i(TAG, "Opening chapter " + chapterId + " on " + chapterUrl.toHttpUrl().host)
                loadUrl(chapterUrl)
            }
        } catch (e: WebViewTimeoutException) {
            throw IOException("Scan-Manga : aucune requête du lecteur ($lastState). Vérifiez l'accès dans la WebView.", e)
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                runCatching { restoreHeaders?.invoke() }
                    .onFailure { Log.w(TAG, "Could not restore WebView compatibility setting", it) }
            }
        }
    }

    private suspend fun sendCall(call: ReaderCall, chapterId: Int, userAgent: String): String {
        check(ScanMangaChapterUrls.isReaderEndpoint(call.url, chapterId))
        val apiOrigin = "https://bqj.scan-manga.com"
        val request = JSONObject()
            .put("url", call.url)
            .put("headers", call.headers)
            .put("body", call.body)
        var started = false
        var reading = false
        return try {
            runWebView<String>(timeout = 22.seconds) {
                if (this.userAgent != userAgent) this.userAgent = userAgent
                blockImages = true
                onReceivedError { resource, error ->
                    if (resource.isForMainFrame) reject(IOException("Scan-Manga : " + error.description))
                }
                poll(500.milliseconds) {
                    if (reading) return@poll
                    reading = true
                    evaluateJs(
                        """(function() {
                            return JSON.stringify({
                                origin: location.origin,
                                ready: document.readyState,
                                challenge: !!window._cf_chl_opt || !!document.querySelector('#challenge-form'),
                                response: window.__collectionFrReaderReply || null
                            });
                        })();""",
                    ) { result ->
                        reading = false
                        val snapshot = result.parseAs<String?>() ?: return@evaluateJs
                        val state = JSONObject(snapshot)
                        if (state.optBoolean("challenge")) {
                            reject(ChallengeRequired())
                            return@evaluateJs
                        }
                        if (state.optString("origin") != apiOrigin || state.optString("ready") != "complete") return@evaluateJs
                        if (!started) {
                            started = true
                            evaluateJs(
                                """
                                ((call) => {
                                    fetch(call.url, {
                                        method: "POST",
                                        headers: {...call.headers, "X-Requested-With": "XMLHttpRequest"},
                                        body: call.body,
                                        credentials: "omit",
                                        redirect: "error"
                                    }).then(response => response.text().then(body => ({status: response.status, body})))
                                    .catch(() => ({status: 0, body: ""}))
                                    .then(reply => { window.__collectionFrReaderReply = reply; });
                                })($request);
                                """.trimIndent(),
                            )
                        }
                        val reply = state.optJSONObject("response") ?: return@evaluateJs
                        val status = reply.optInt("status")
                        val body = reply.optString("body")
                        Log.i(TAG, "Page-list API status: $status; nonempty: " + body.isNotBlank())
                        when {
                            status == 403 -> reject(ChallengeRequired())
                            status != 200 -> reject(IOException("Scan-Manga : API du lecteur HTTP $status."))
                            body.isBlank() -> reject(IOException("Scan-Manga : réponse API du lecteur vide."))
                            else -> resolve(body)
                        }
                    }
                }
                loadUrl("$apiOrigin/")
            }
        } catch (e: WebViewTimeoutException) {
            throw IOException("Scan-Manga : délai de réponse de l'API du lecteur dépassé.", e)
        }
    }
}
