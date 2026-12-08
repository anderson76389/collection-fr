package eu.kanade.tachiyomi.extension.fr.scanmanga

import android.annotation.SuppressLint
import android.os.Build
import android.webkit.WebView
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Source-local restoration of the pre-December 5 WebView configuration.
 * Use the installed provider's own boundary classes; do not introduce a new
 * AndroidX runtime dependency or change the shared browser implementation.
 */
internal object ScanMangaWebViewCompat {
    private fun InvocationHandler.callBoundary(
        loader: ClassLoader,
        interfaceName: String,
        methodName: String,
        parameterTypes: Array<Class<*>>,
        vararg arguments: Any?,
    ): Any? {
        val boundary = Class.forName("org.chromium.support_lib_boundary.$interfaceName", false, loader)
        val proxy = Proxy.newProxyInstance(loader, arrayOf(boundary), this)
        return try {
            boundary.getMethod(methodName, *parameterTypes).invoke(proxy, *arguments)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    /**
     * Restore the optional app-header compatibility setting for this source only.
     * Called on the main thread before navigation. Never change authentication
     * cookies, the user agent, TLS, or challenge handling. Return a cleanup
     * callback only if this invocation installed the setting successfully.
     */
    fun configure(view: WebView, domain: String): (() -> Unit)? {
        if (domain != "scan-manga.com") return null
        val loader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WebView.getWebViewClassLoader()
        } else {
            @SuppressLint("DiscouragedPrivateApi")
            WebView::class.java.getDeclaredMethod("getFactory")
                .apply { isAccessible = true }
                .invoke(null).javaClass.classLoader!!
        }
        val glue = Class.forName("org.chromium.support_lib_glue.SupportLibReflectionUtil", false, loader)
        val factory = glue.getDeclaredMethod("createWebViewProviderFactory")
            .invoke(null) as InvocationHandler
        val features = factory.callBoundary(
            loader,
            "WebViewProviderFactoryBoundaryInterface",
            "getSupportedFeatures",
            emptyArray(),
        ) as Array<*>
        if ("CUSTOM_REQUEST_HEADERS" !in features || "MULTI_PROFILE" !in features) return null
        val provider = factory.callBoundary(
            loader,
            "WebViewProviderFactoryBoundaryInterface",
            "createWebView",
            arrayOf(WebView::class.java),
            view,
        ) as InvocationHandler
        val profile = provider.callBoundary(
            loader,
            "WebViewProviderBoundaryInterface",
            "getProfile",
            emptyArray(),
        ) as InvocationHandler
        profile.callBoundary(
            loader,
            "ProfileBoundaryInterface",
            "addOriginMatchedHeader",
            arrayOf(String::class.java, String::class.java, Set::class.java),
            "X-Requested-With",
            "",
            setOf("https://$domain", "https://*.$domain"),
        )
        return {
            profile.callBoundary(
                loader,
                "ProfileBoundaryInterface",
                "clearOriginMatchedHeader",
                arrayOf(String::class.java, String::class.java),
                "X-Requested-With",
                "",
            )
            Unit
        }
    }
}
