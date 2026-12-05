package eu.kanade.tachiyomi.extension.fr.scanmanga

import android.annotation.SuppressLint
import android.content.res.Resources
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Source-local reader: observe the site's actual /lel/ response in the chapter
 * WebView, without aborting or replaying its request in a different origin.
 *
 * Intentionally kept inside Scan-Manga: no shared WebView/core behavior is changed.
 */
internal object ScanMangaReader {
    class ChallengeRequired : Exception("Cloudflare demande une vérification dans la WebView.")

    // Chromium's reflection bridge resolves each Method's declaring class by its exact
    // fully-qualified name in the WebView APK. Use the provider's own boundary classes
    // instead of source-local copies (core already bundles some of those interfaces).
    private fun InvocationHandler.callWebViewBoundary(
        webViewClassLoader: ClassLoader,
        interfaceName: String,
        methodName: String,
        parameterTypes: Array<Class<*>>,
        vararg arguments: Any?,
    ): Any? {
        val boundary = Class.forName(
            "org.chromium.support_lib_boundary.$interfaceName",
            false,
            webViewClassLoader,
        )
        val proxy = Proxy.newProxyInstance(webViewClassLoader, arrayOf(boundary), this)
        return try {
            boundary.getMethod(methodName, *parameterTypes).invoke(proxy, *arguments)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    /**
     * The current site returns a fake 404 when WebView injects its default
     * X-Requested-With. Chromium 142+ can override it per origin.
     */
    private fun configureReaderHeaders(view: WebView, domain: String, script: String) {
        val webViewClassLoader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WebView.getWebViewClassLoader()
        } else {
            @SuppressLint("DiscouragedPrivateApi")
            WebView::class.java.getDeclaredMethod("getFactory")
                .apply { isAccessible = true }
                .invoke(null).javaClass.classLoader!!
        }
        val glue = Class.forName(
            "org.chromium.support_lib_glue.SupportLibReflectionUtil",
            false,
            webViewClassLoader,
        )
        val factory = glue.getDeclaredMethod("createWebViewProviderFactory")
            .invoke(null) as InvocationHandler
        val supportedFeatures = factory.callWebViewBoundary(
            webViewClassLoader,
            "WebViewProviderFactoryBoundaryInterface",
            "getSupportedFeatures",
            emptyArray(),
        ) as Array<*>
        val features = supportedFeatures.filterIsInstance<String>().toSet()
        if (
            "CUSTOM_REQUEST_HEADERS" !in features ||
            "MULTI_PROFILE" !in features ||
            "DOCUMENT_START_SCRIPT:1" !in features
        ) {
            throw IllegalStateException("Mettez à jour Android System WebView (Chromium 142 minimum).")
        }
        val provider = factory.callWebViewBoundary(
            webViewClassLoader,
            "WebViewProviderFactoryBoundaryInterface",
            "createWebView",
            arrayOf(WebView::class.java),
            view,
        ) as InvocationHandler
        val profile = provider.callWebViewBoundary(
            webViewClassLoader,
            "WebViewProviderBoundaryInterface",
            "getProfile",
            emptyArray(),
        ) as InvocationHandler
        profile.callWebViewBoundary(
            webViewClassLoader,
            "ProfileBoundaryInterface",
            "clearOriginMatchedHeader",
            arrayOf(String::class.java, String::class.java),
            "X-Requested-With",
            "",
        )
        profile.callWebViewBoundary(
            webViewClassLoader,
            "ProfileBoundaryInterface",
            "addOriginMatchedHeader",
            arrayOf(String::class.java, String::class.java, Set::class.java),
            "X-Requested-With",
            "",
            setOf("https://*.$domain"),
        )
        // The hook must run before the site's own scripts build the dynamic lel request.
        provider.callWebViewBoundary(
            webViewClassLoader,
            "WebViewProviderBoundaryInterface",
            "addDocumentStartJavaScript",
            arrayOf(String::class.java, Array<String>::class.java),
            script,
            arrayOf("https://*.$domain"),
        )
    }

    private val readerSlot = Semaphore(1)

    fun capture(chapterUrl: String, chapterId: Int, userAgent: String): String {
        if (!readerSlot.tryAcquire(3, TimeUnit.SECONDS)) throw IOException("Scan-Manga : un autre chapitre est en cours de chargement.")
        return try {
            captureResponse(chapterUrl, chapterId, userAgent)
        } finally {
            readerSlot.release()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun captureResponse(chapterUrl: String, chapterId: Int, userAgent: String): String {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Le lecteur Scan-Manga ne doit pas bloquer le fil principal Android."
        }

        val url = chapterUrl.toHttpUrl()
        val domain = url.topPrivateDomain() ?: throw IllegalArgumentException("Domaine invalide")
        val expectedHost = "bqj.$domain"
        val expectedPath = "/lel/$chapterId.json"
        val bridgeName = "makoffLel" + UUID.randomUUID().toString().replace("-", "")
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val payload = AtomicReference<String?>()
        val pageState = AtomicReference("navigation non terminée")
        val failure = AtomicReference<Exception?>()
        val viewRef = AtomicReference<WebView?>()
        val main = Handler(Looper.getMainLooper())

        fun fail(e: Exception) {
            if (completed.compareAndSet(false, true)) {
                failure.set(e)
                latch.countDown()
            }
        }

        val bridge = object {
            @JavascriptInterface
            fun post(message: String) {
                if (completed.get()) return
                try {
                    val data = JSONObject(message)
                    val capturedUrl = data.getString("url").toHttpUrlOrNull() ?: return
                    if (capturedUrl.scheme != "https" || capturedUrl.host != expectedHost ||
                        capturedUrl.encodedPath != expectedPath
                    ) {
                        return
                    }
                    val code = data.optInt("status")
                    val body = data.optString("body")
                    if (code != 200 || body.isBlank()) {
                        val message = when {
                            code == 0 -> "Scan-Manga : aucune réponse du lecteur."
                            body.isBlank() -> "Scan-Manga : API lecteur HTTP $code, réponse vide."
                            else -> "Scan-Manga : API lecteur HTTP $code."
                        }
                        fail(IOException(message))
                        return
                    }
                    if (completed.compareAndSet(false, true)) {
                        payload.set(body)
                        latch.countDown()
                    }
                } catch (_: Exception) {
                    // Other frames and scripts cannot inject invalid reader requests.
                }
            }
        }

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
                        window.$bridgeName.post(JSON.stringify({url: url, status: status, body: body}));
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
                                }
                            } catch (_) {}
                            report(target, this.status, body);
                        }, {once: true});
                    }
                    return originalSend.apply(this, arguments);
                };
            })();
        """.trimIndent()

        main.post {
            if (completed.get()) return@post
            try {
                val view = WebView(keiyoushi.utils.applicationContext)
                viewRef.set(view)
                view.settings.javaScriptEnabled = true
                view.settings.domStorageEnabled = true
                view.settings.userAgentString = userAgent
                // Allow normal reader rendering; the site may start its reader after image/layout events.
                view.settings.blockNetworkImage = false
                // Keep viewport-triggered reader scripts functional without attaching a visible view.
                val display = Resources.getSystem().displayMetrics
                view.layoutParams = ViewGroup.LayoutParams(display.widthPixels, display.heightPixels)
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(display.widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(display.heightPixels, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, display.widthPixels, display.heightPixels)
                view.addJavascriptInterface(bridge, bridgeName)
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (url?.toHttpUrlOrNull()?.topPrivateDomain() == domain) {
                            pageState.set("page chargée, attente du lecteur")
                            view?.evaluateJavascript(hook, null)
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            fail(IllegalStateException(error?.description?.toString() ?: "Erreur réseau Scan-Manga"))
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            val status = errorResponse?.statusCode ?: 0
                            when (status) {
                                403, 503 -> fail(ChallengeRequired())
                                in 400..599 -> fail(IllegalStateException("La page Scan-Manga renvoie HTTP $status."))
                            }
                        }
                    }
                }
                configureReaderHeaders(view, domain, hook)

                val poll = object : Runnable {
                    override fun run() {
                        if (completed.get()) return
                        view.evaluateJavascript(
                            """(function () {
                                const button = [...document.querySelectorAll('.oui-avertissement-btn')]
                                  .find(b => b.offsetParent !== null);
                                const status = performance.getEntriesByType('navigation')[0]?.responseStatus || 0;
                                if (window._cf_chl_opt || document.querySelector('#challenge-form')) return 'challenge';
                                if (button) return 'warning';
                                if (status >= 400) return 'http:' + status;
                                return document.readyState + ':' + (!!window.__collectionFrReaderObserver);
                            })();""",
                        ) { value ->
                            when (val state = value.trim('"')) {
                                "challenge" -> fail(ChallengeRequired())
                                "warning" -> fail(IOException("Scan-Manga : confirmez l'avertissement dans la WebView du chapitre puis réessayez."))
                                else -> {
                                    if (state.startsWith("http:")) {
                                        fail(IOException("Scan-Manga : le chapitre répond HTTP " + state.substringAfter(':')))
                                    } else {
                                        pageState.set(state)
                                    }
                                }
                            }
                        }
                        if (!completed.get()) main.postDelayed(this, 700L)
                    }
                }
                main.postDelayed(poll, 700L)
                view.loadUrl(chapterUrl)
            } catch (e: Exception) {
                fail(IllegalStateException("Impossible de démarrer la WebView Scan-Manga : ${e.message}", e))
            }
        }

        val finished = try {
            latch.await(25, TimeUnit.SECONDS)
        } finally {
            completed.set(true)
            main.post {
                viewRef.getAndSet(null)?.let { view ->
                    runCatching {
                        view.stopLoading()
                        view.removeJavascriptInterface(bridgeName)
                        view.destroy()
                    }
                }
            }
        }
        if (!finished) {
            throw IOException(
                "Scan-Manga : aucune réponse du lecteur après 25 secondes (état : ${pageState.get()}). Vérifiez le chapitre dans la WebView.",
            )
        }
        failure.get()?.let { throw it }
        return payload.get() ?: throw IOException("Le lecteur Scan-Manga n'a pas transmis les pages.")
    }
}
