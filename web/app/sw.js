// Hand-rolled service worker (no Workbox — that assumes build-time manifest
// injection, which fights the no-bundler decision for this app). Caches only
// the static app shell, cache-first, versioned; never touches user data
// (IndexedDB/Cache API stay cleanly separated).
const CACHE_NAME = "chompass-shell-v58";
// Copied from src/lib/version.js (service workers cannot import ES modules
// here; version-parity.test.js keeps the two strings equal).
const APP_VERSION = "6.3.1";

importScripts("./offline-manifest.js");
const { buildId, assets } = self.offlineManifest;
const buildCache = CACHE_NAME + "-" + buildId;
const paths = new Set(assets.map(item => new URL(item.url, self.registration.scope).href));

async function cacheAsset(cache, asset) {
  const response = await fetch(asset.url, { cache: "reload" });
  if (!response.ok) throw new Error("Missing offline resource " + asset.url);
  const bytes = await response.clone().arrayBuffer();
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  const hash = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, "0")).join("");
  if (hash !== asset.sha256) throw new Error("Offline resource changed " + asset.url);
  await cache.put(asset.url, response);
}

async function installBuild() {
  const cache = await caches.open(buildCache);
  if (await cache.match("./.ready")) return;
  for (let first = 0; first < assets.length; first += 8) {
    await Promise.all(assets.slice(first, first + 8).map(asset => cacheAsset(cache, asset)));
  }
  await cache.put("./.ready", new Response(buildId));
}

self.addEventListener("install", event => event.waitUntil(installBuild()));

// Wait in the "waiting" state (instead of skipWaiting() on install) so an
// update never yanks the cache/scripts out from under an open tab mid-session.
// The page decides when to activate, via the update toast in app.js.
self.addEventListener("message", (event) => {
  if (event.data === "SKIP_WAITING") self.skipWaiting();
  // The update toast asks the waiting worker which version it carries.
  if (event.data?.type === "get-version" && event.source) {
    event.source.postMessage({ type: "version", version: APP_VERSION });
  }
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((names) =>
        Promise.all(
          names.filter(n => n.startsWith("chompass-shell-") && n !== buildCache).map((n) => caches.delete(n)),
        ),
      )
      .then(() => self.clients.claim()),
  );
});

self.addEventListener("fetch", event => {
  const request = event.request;
  if (request.method !== "GET" || request.headers.has("Authorization")) return;
  const url = new URL(request.url);
  if (url.origin !== location.origin) return;
  if (request.mode === "navigate" && url.pathname === new URL(self.registration.scope).pathname) {
    event.respondWith(caches.open(buildCache).then(async cache => await cache.match("./index.html") ?? fetch(request)));
    return;
  }
  if (!paths.has(url.href)) return;
  event.respondWith(caches.open(buildCache).then(async cache => await cache.match(request) ?? fetch(request)));
});
