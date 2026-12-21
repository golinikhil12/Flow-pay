const FLOWPAY_CACHE = 'flowpay-static-shell-v24';
const FLOWPAY_ASSETS = [
    '/static/css/style.css',
    '/static/js/app.js',
    '/static/images/flowpay_logo.png',
    '/static/images/flowpay_wordmark.png',
    '/static/images/offline_mode.jpg',
    '/static/manifest.json',
    '/static/offline-shell.html'
];
const OFFLINE_PAGE_PATHS = new Set(['/', '/tap-to-pay', '/home', '/history', '/reconcile', '/offline']);

self.addEventListener('install', event => {
    event.waitUntil(caches.open(FLOWPAY_CACHE).then(cache => cache.addAll(FLOWPAY_ASSETS)));
    self.skipWaiting();
});

self.addEventListener('activate', event => {
    event.waitUntil(caches.keys().then(keys => Promise.all(
        keys.filter(key => key.startsWith('flowpay-static-') && key !== FLOWPAY_CACHE)
            .map(key => caches.delete(key))
    )));
    self.clients.claim();
});

self.addEventListener('fetch', event => {
    const request = event.request;
    const url = new URL(request.url);
    if (request.method !== 'GET' || url.origin !== self.location.origin) return;

    if (request.mode === 'navigate') {
        if (OFFLINE_PAGE_PATHS.has(url.pathname)) {
            event.respondWith(
                fetch(request).then(response => {
                    if (response.ok) {
                        const copy = response.clone();
                        caches.open(FLOWPAY_CACHE).then(cache => cache.put(request, copy));
                    }
                    return response;
                }).catch(async () => {
                    const cached = await caches.match(request);
                    return cached || caches.match('/static/offline-shell.html');
                })
            );
            return;
        }
        event.respondWith(
            fetch(request).catch(async () => {
                const cached = await caches.match('/static/offline-shell.html');
                return cached || new Response('Offline Mode — Internet required for this page.', { status: 503, headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
            })
        );
        return;
    }

    if (!url.pathname.startsWith('/static/')) return;
    event.respondWith(fetch(request).then(response => {
        if (response.ok) {
            const copy = response.clone();
            caches.open(FLOWPAY_CACHE).then(cache => cache.put(request, copy));
        }
        return response;
    }).catch(() => caches.match(request)));
});
