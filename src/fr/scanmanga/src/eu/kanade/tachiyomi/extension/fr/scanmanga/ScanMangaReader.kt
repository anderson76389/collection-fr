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
 * Observe the ordinary chapter navigation using the same lifecycle-managed WebView
 * helper as other sources. Keep the source-local WebView compatibility settings
 * separate from shared core. A refused response still requires user verification.
 */
internal object ScanMangaReader {
    class ChallengeRequired : Exception("Cloudflare demande une vérification dans la WebView.")

    private class ChapterNotFound(val url: String) : IOException("Scan-Manga : page du chapitre HTTP 404 ($url).")

    data class CapturedResponse(val body: String, val chapterUrl: String)

    private val readerSlot = Semaphore(1)

    fun capture(chapterUrl: String, chapterId: Int, userAgent: String): CapturedResponse {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Le lecteur Scan-Manga ne doit pas bloquer le fil principal Android."
        }
        if (!readerSlot.tryAcquire(3, TimeUnit.SECONDS)) throw IOException("Scan-Manga : un autre chapitre est en cours de chargement.")
        return try {
            runBlocking {
                val deadline = System.nanoTime() + 30.seconds.inWholeNanoseconds
                try {
                    captureResponse(chapterUrl, chapterId, userAgent, 30.seconds)
                } catch (e: ChapterNotFound) {
                    val alternate = ScanMangaChapterUrls.alternateChapterUrl(chapterUrl) ?: throw e
                    // A redirect may already have reached the alternate host.
                    if (e.url.toHttpUrlOrNull()?.host == alternate.toHttpUrl().host) throw e
                    val remaining = (deadline - System.nanoTime()).nanoseconds
                    if (remaining <= Duration.ZERO) throw e
                    captureResponse(alternate, chapterId, userAgent, remaining)
                }
            }
        } finally {
            readerSlot.release()
        }
    }

    @OptIn(NativeWebViewApi::class)
    private suspend fun captureResponse(
        chapterUrl: String,
        chapterId: Int,
        userAgent: String,
        timeout: Duration,
    ): CapturedResponse {
        val domain = chapterUrl.toHttpUrl().topPrivateDomain() ?: throw IOException("Domaine Scan-Manga invalide.")
        val expectedHost = "bqj.$domain"
        val expectedPath = "/lel/$chapterId.json"
        val hook = """
            (function () {
                if (window.__collectionFrReaderObserver) return;
                window.__collectionFrReaderObserver = true;
                const matches = function(input) {
                    try {
                        const url = new URL(String((input && input.url) || input), location.href);
                        return url.protocol === "https:" &&
                            url.host === "$expectedHost" &&
                            url.pathname === "$expectedPath" ? url.href : null;
                    } catch (_) {
                        return null;
                    }
                };
                const report = function(url, status, body) {
                    try {
                        const previous = window.__collectionFrReaderResponse;
                        // Do not discard a real response if a later request is empty.
                        if (previous && previous.status === 200 && previous.body &&
                            !(status === 200 && typeof body === "string" && body.trim())) return;
                        window.__collectionFrReaderResponse = {url: url, status: status, body: body};
                    } catch (_) {}
                };
                const originalFetch = window.fetch;
                if (originalFetch) {
                    window.fetch = function(input, init) {
                        const target = matches(input);
                        const pending = originalFetch.apply(this, arguments);
                        if (!target) return pending;
                        // Observe a clone, leaving the site's original response and credentials intact.
                        pending.then(function(response) {
                            response.clone().text()
                                .then(body => report(target, response.status, body))
                                .catch(() => report(target, response.status, ""));
                        }, function() {
                            report(target, 0, "");
                        });
                        return pending;
                    };
                }
                const originalOpen = XMLHttpRequest.prototype.open;
                const originalSend = XMLHttpRequest.prototype.send;
                const requests = new WeakMap();
                XMLHttpRequest.prototype.open = function(method, url) {
                    const result = originalOpen.apply(this, arguments);
                    requests.set(this, matches(url));
                    return result;
                };
                XMLHttpRequest.prototype.send = function() {
                    const target = requests.get(this);
                    if (target) {
                        this.addEventListener("loadend", function() {
                            let body = "";
                            try {
                                if (!this.responseType || this.responseType === "text") {
                                    body = this.responseText;
                                } else if (this.responseType === "json" && this.response != null) {
                                    body = JSON.stringify(this.response);
                                } else if (this.responseType === "arraybuffer" && this.response) {
                                    body = new TextDecoder("utf-8").decode(this.response);
                                } else if (this.responseType === "blob" && this.response) {
                                    const status = this.status;
                                    this.response.text().then(text => report(target, status, text))
                                        .catch(() => report(target, status, ""));
                                    return;
                                }
                            } catch (_) {}
                            report(target, this.status, body);
                        }, {once: true});
                    }
                    return originalSend.apply(this, arguments);
                };
            })();
        """.trimIndent()

        var lastState = "navigation"
        var restoreHeaders: (() -> Unit)? = null
        return try {
            runWebView<CapturedResponse>(timeout = timeout) {
                javaScriptEnabled = true
                domStorageEnabled = true
                blockImages = false
                // Keep the installed browser's real user agent; no invented browser identity.
                if (this.userAgent != userAgent) this.userAgent = userAgent
                val origins = setOf("https://$domain", "https://*.$domain")
                withNativeWebView { view ->
                    restoreHeaders = runCatching { ScanMangaWebViewCompat.configure(view, domain) }
                        .onFailure { Log.w("CollectionFrScanManga", "WebView compatibility unavailable", it) }
                        .getOrNull()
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
                                response: window.__collectionFrReaderResponse || null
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
                        val response = data.optJSONObject("response") ?: return@evaluateJs
                        val url = response.optString("url").toHttpUrlOrNull() ?: return@evaluateJs
                        if (url.scheme != "https" || url.host != expectedHost || url.encodedPath != expectedPath) return@evaluateJs
                        val code = response.optInt("status")
                        val body = response.optString("body")
                        if (code == 200 && body.isNotBlank()) {
                            resolve(CapturedResponse(body, currentUrl.toString()))
                        } else {
                            lastState = "API HTTP $code" + if (body.isBlank()) " vide" else ""
                            if (code == 403) {
                                reject(ChallengeRequired())
                            } else if (code >= 400) {
                                reject(IOException("Scan-Manga : API du lecteur HTTP $code."))
                            }
                        }
                    }
                }
                loadUrl(chapterUrl)
            }
        } catch (e: WebViewTimeoutException) {
            throw IOException("Scan-Manga : aucune réponse du lecteur ($lastState). Vérifiez l'accès dans la WebView.", e)
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                runCatching { restoreHeaders?.invoke() }
                    .onFailure { Log.w("CollectionFrScanManga", "Could not restore WebView compatibility setting", it) }
            }
        }
    }
}
