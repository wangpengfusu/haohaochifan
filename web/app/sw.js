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
const scope = self.registration.scope;
const prefix = CACHE_NAME + "-" + encodeURIComponent(scope) + "-";
const buildCache = prefix + buildId;
const clientsByBuild = new Map();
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
  if (event.data === "SKIP_WAITING") event.waitUntil(self.skipWaiting());
  if (event.data?.type === "app-build" && event.source && /^[a-f0-9]{20}$/.test(event.data.id)) {
    clientsByBuild.set(event.source.id, event.data.id);
    event.waitUntil(pruneBuilds());
  }
  // The update toast asks the waiting worker which version it carries.
  if (event.data?.type === "get-version" && event.source) {
    event.source.postMessage({ type: "version", version: APP_VERSION });
  }
});

async function pruneBuilds() {
  const windows = (await self.clients.matchAll({ type: "window", includeUncontrolled: true }))
    .filter(client => client.url.startsWith(scope));
  const live = new Set([buildId, self.offlineManifest.previousId]);
  for (const client of windows) {
    const id = clientsByBuild.get(client.id);
    if (!id) {
      client.postMessage({ type: "report-build" });
      return;
    }
    live.add(id);
  }
  for (const name of await caches.keys()) {
    if (!name.startsWith(prefix) || live.has(name.slice(prefix.length))) continue;
    // An installing or waiting release may already have its ready marker.
    if (await caches.match("./.activated", { cacheName: name })) await caches.delete(name);
  }
}

self.addEventListener("activate", event => {
  event.waitUntil((async () => {
    const cache = await caches.open(buildCache);
    await cache.put("./.activated", new Response(buildId));
    await self.clients.claim();
    await pruneBuilds();
  })());
});

async function versionedAsset(request, id, clientId) {
  const cacheName = prefix + id;
  const hit = await caches.match(request, { cacheName });
  if (hit && await caches.match("./.ready", { cacheName })) return hit;
  try {
    const response = await fetch(request);
    if (response.ok) return response;
  } catch { /* A missing immutable module needs a user-controlled reload. */ }
  const client = clientId && await self.clients.get(clientId);
  client?.postMessage({ type: "release-unavailable" });
  return Response.error();
}

self.addEventListener("fetch", event => {
  const request = event.request;
  if (request.method !== "GET" || request.headers.has("Authorization")) return;
  const url = new URL(request.url);
  if (url.origin !== location.origin) return;
  const relative = url.href.startsWith(scope) ? url.href.slice(scope.length) : "";
  const release = /^releases\/([a-f0-9]{20})\//.exec(relative);
  if (release) {
    event.respondWith(versionedAsset(request, release[1], event.clientId));
    return;
  }
  if (request.mode === "navigate" && [scope, scope + "index.html"].includes(url.origin + url.pathname)) {
    event.respondWith(caches.open(buildCache).then(async cache => await cache.match("./index.html") ?? fetch(request)));
    return;
  }
  if (!paths.has(url.href)) return;
  event.respondWith(caches.open(buildCache).then(async cache => await cache.match(request) ?? fetch(request)));
});
