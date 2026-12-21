package eu.kanade.tachiyomi.extension.fr.scanmanga

import android.app.AlertDialog
import android.os.Looper
import android.view.ViewGroup
import keiyoushi.utils.NativeWebViewApi
import keiyoushi.utils.WebViewTimeoutException
import keiyoushi.utils.parseAs
import keiyoushi.utils.runWebView
import keiyoushi.utils.ui.topActivity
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

/** Observe the response of the chapter's own reader without interrupting or replaying it. */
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
                val deadline = System.nanoTime() + 65.seconds.inWholeNanoseconds
                try {
                    captureCall(chapterUrl, chapterId, userAgent, 65.seconds)
                } catch (e: ChapterNotFound) {
                    val alternate = ScanMangaChapterUrls.alternateChapterUrl(chapterUrl) ?: throw e
                    if (e.url.toHttpUrlOrNull()?.host == alternate.toHttpUrl().host) throw e
                    val remaining = (deadline - System.nanoTime()).nanoseconds
                    if (remaining <= Duration.ZERO) throw e
                    captureCall(alternate, chapterId, userAgent, remaining)
                }
            }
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
    ): CapturedResponse {
        val domain = chapterUrl.toHttpUrl().topPrivateDomain() ?: throw IOException("Domaine Scan-Manga invalide.")
        val hook = ScanMangaObserver.script(chapterId)

        var lastState = "navigation"
        var verificationPending = false
        var verification: AlertDialog? = null
        val started = System.nanoTime()
        return try {
            runWebView<CapturedResponse>(timeout = timeout) {
                javaScriptEnabled = true
                domStorageEnabled = true
                blockImages = false
                if (this.userAgent != userAgent) this.userAgent = userAgent
                val origins = setOf("https://$domain", "https://*.$domain")
                injectAtDocumentStart(hook, origins)
                onPageStarted { url ->
                    val target = url.toHttpUrlOrNull()
                    if (target == null || target.scheme != "https" || target.topPrivateDomain() != domain) {
                        stopLoading()
                        reject(IOException("Scan-Manga : redirection externe refusée."))
                    }
                }
                onPageFinished { evaluateJs(hook) }
                onReceivedError { request, error ->
                    if (request.isForMainFrame) reject(IOException("Scan-Manga : " + error.description))
                }
                var reading = false
                poll(300.milliseconds) {
                    if (verification == null && (System.nanoTime() - started).nanoseconds >= 20.seconds) {
                        reject(IOException("Scan-Manga : délai de chargement du chapitre dépassé."))
                        return@poll
                    }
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
                                challenge: !!window.__collectionFrVerification || !!document.querySelector('#challenge-form'),
                                warning: !!button,
                                failed: !!window.__collectionFrReaderCaptureFailed,
                                reply: window.__collectionFrReply || null
                            });
                        })();""",
                    ) { result ->
                        reading = false
                        val snapshot = result.parseAs<String?>() ?: return@evaluateJs
                        val data = JSONObject(snapshot)
                        val currentUrl = data.optString("url").toHttpUrlOrNull() ?: return@evaluateJs
                        if (currentUrl.topPrivateDomain() != domain) return@evaluateJs
                        lastState = data.optString("ready")
                        // Allow the site's intermediate page to finish its own navigation.
                        // A plain HTTP 403 is not evidence of an interactive verification.
                        verificationPending = data.optBoolean("challenge") && data.isNull("reply")
                        if (lastState == "loading") return@evaluateJs
                        if (verificationPending || data.optBoolean("warning")) {
                            if (verification == null) {
                                withNativeWebView { view ->
                                    val activity = runCatching { topActivity() }.getOrNull()
                                    if (activity == null || !activity.javaClass.name.endsWith(".ReaderActivity")) {
                                        reject(ChallengeRequired())
                                        return@withNativeWebView
                                    }
                                    // Let the reader complete the site's own check in this same tab.
                                    // Never auto-confirm a challenge or an age warning.
                                    val dialog = AlertDialog.Builder(activity)
                                        .setTitle("Scan-Manga · " + currentUrl.host)
                                        .setView(view)
                                        .setNegativeButton("Annuler") { _, _ -> reject(IOException("Vérification annulée.")) }
                                        .setOnCancelListener { reject(IOException("Vérification annulée.")) }
                                        .create()
                                    verification = dialog
                                    dialog.setCanceledOnTouchOutside(false)
                                    dialog.show()
                                    dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                                }
                            }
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
                        if (data.optBoolean("failed")) {
                            reject(IOException("Scan-Manga : impossible de lire la réponse du lecteur."))
                            return@evaluateJs
                        }
                        if (ScanMangaChapterUrls.chapterId(currentUrl.toString()) != chapterId) return@evaluateJs
                        val reply = data.optJSONObject("reply") ?: return@evaluateJs
                        val code = reply.optInt("status")
                        val body = reply.optString("body")
                        when {
                            code == 0 -> reject(IOException("Scan-Manga : connexion au lecteur interrompue."))
                            code != 200 -> reject(IOException("Scan-Manga : erreur HTTP $code du lecteur."))
                            body.isBlank() -> reject(IOException("Scan-Manga : le lecteur a renvoyé une liste vide."))
                            else -> resolve(CapturedResponse(body, currentUrl.toString()))
                        }
                    }
                }
                // Keep navigation consistent with headersBuilder, without leaking the app package.
                loadUrl(chapterUrl, mapOf("X-Requested-With" to "", "Accept-Language" to "fr-FR,fr;q=0.9"))
            }
        } catch (e: WebViewTimeoutException) {
            if (verificationPending) throw ChallengeRequired()
            throw IOException("Scan-Manga : le lecteur ne répond pas ($lastState). Ouvrez le chapitre dans la WebView pour vérifier son accès.", e)
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                verification?.dismiss()
            }
        }
    }
}
