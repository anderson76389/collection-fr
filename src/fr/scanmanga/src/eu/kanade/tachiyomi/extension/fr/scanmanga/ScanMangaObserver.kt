package eu.kanade.tachiyomi.extension.fr.scanmanga

internal object ScanMangaObserver {
    fun script(chapterId: Int) = """
        (function () {
            if (window !== window.top || window.__collectionFrReaderObserver) return;
            window.__collectionFrReaderObserver = true;
            // A plain error document can also have Cloudflare metadata.
            const checkPage = () => {
                window.__collectionFrVerification = !!window._cf_chl_opt?.cType;
            };
            if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', checkPage, {once: true});
            } else {
                checkPage();
            }
            const matches = function (url) {
                try {
                    const target = new URL(url, location.href);
                    return target.origin === 'https://bqj.scan-manga.com' && target.pathname === '/lel/$chapterId.json';
                } catch (_) { return false; }
            };
            const save = function (status, body) {
                window.__collectionFrReply = {status: status, body: body};
            };
            const failed = function () { window.__collectionFrReaderCaptureFailed = true; };
            const original = window.fetch;
            if (original) {
                window.fetch = function () {
                    const pending = original.apply(this, arguments);
                    pending.then(function (response) {
                        if (!matches(response.url)) return;
                        if (!response.ok) { save(response.status, ''); return; }
                        return response.clone().text().then(function (body) { save(response.status, body); });
                    }, function () {}).catch(failed);
                    return pending;
                };
            }
            const proto = window.XMLHttpRequest && window.XMLHttpRequest.prototype;
            if (proto) {
                const send = proto.send;
                proto.send = function () {
                    this.addEventListener('loadend', function () {
                        if (!matches(this.responseURL)) return;
                        try {
                            const body = this.responseType === 'json' ? JSON.stringify(this.response) : this.responseText;
                            save(this.status, body);
                        } catch (_) { failed(); }
                    }, {once: true});
                    return send.apply(this, arguments);
                };
            }
        })();
    """.trimIndent()
}
