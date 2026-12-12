// @ts-check
/**
 * Build / apply sync-1.0 documents against IndexedDB, and optional WebDAV sync.
 */
import { prefs, getDatabase } from "./db.js";
import { parseSyncDocument } from "./chompass-core/sync-format.js";
import { commitAfterReads } from "../../vendor/idb.js";
import { readSyncSnapshot, mergeRemoteSyncDocument } from "./sync-storage.js";

export async function buildLocalSyncDocument() {
  return (await readSyncSnapshot(await getDatabase())).document;
}

export async function importAndMergeSyncDocument(incoming) {
  return (await mergeRemoteSyncDocument(await getDatabase(), incoming)).document;
}

export async function applySyncDocument(doc) {
  return importAndMergeSyncDocument(doc);
}

/**
 * Normalize a user-entered WebDAV file URL.
 * Missing scheme → https; collapses stacked schemes (https://https://…).
 * @param {string} raw
 * @returns {string}
 */
export function normalizeWebDavUrl(raw) {
  let rest = (raw ?? "").trim();
  if (!rest) return rest;

  let preferHttp = false;
  let sawScheme = false;
  while (true) {
    const lower = rest.toLowerCase();
    if (lower.startsWith("https://")) {
      rest = rest.slice(8);
      preferHttp = false;
      sawScheme = true;
    } else if (lower.startsWith("http://")) {
      rest = rest.slice(7);
      if (!sawScheme) preferHttp = true;
      sawScheme = true;
    } else {
      break;
    }
  }
  rest = rest.replace(/^\/+/, "");
  if (!rest) return (raw ?? "").trim();
  return `${preferHttp ? "http" : "https"}://${rest}`;
}

/**
 * @returns {Promise<{ url: string, username: string, password: string, etag: string|null, lastSyncAt: string|null, autoSync: boolean, autoSyncDay: string|null, pendingReason: string|null }>}
 */
export async function loadWebDavSettings() {
  const p = await prefs.load();
  const cfg = p.webdav ?? {};
  const tx = (await getDatabase()).transaction("collectionEpochs", "readonly");
  const epoch = await commitAfterReads(tx, [tx.objectStore("collectionEpochs").get("sync")], row => row?.epoch ?? 0);
  return {
    url: cfg.url ?? "",
    username: cfg.username ?? "",
    password: cfg.password ?? "",
    etag: cfg.etag ?? null,
    lastSyncAt: cfg.lastSyncAt ?? null,
    autoSync: cfg.autoSync === true,
    autoSyncDay: cfg.autoSyncDay ?? null,
    pendingReason: cfg.pendingReason ?? (cfg.url && epoch > (cfg.syncedEpoch ?? 0) ? "local_changes" : null),
  };
}

/**
 * @param {{ url: string, username: string, password: string, etag?: string|null, lastSyncAt?: string|null, autoSync?: boolean, autoSyncDay?: string|null }} cfg
 */
export async function saveWebDavSettings(cfg) {
  const url = normalizeWebDavUrl(cfg.url);
  const username = cfg.username.trim();
  const tx = (await getDatabase()).transaction("prefs", "readwrite");
  const store = tx.objectStore("prefs");
  await commitAfterReads(tx, [store.get("singleton")], raw => {
    const current = raw?.webdav;
    const same = current?.url === url && current?.username === username;
    store.put({ id: "singleton", ...raw, webdav: {
      ...(same ? current : {}), url, username, password: cfg.password, autoSync: cfg.autoSync === true,
      autoSyncDay: same ? cfg.autoSyncDay ?? current.autoSyncDay : null,
    } });
  });
}

async function recordExchange(cfg, pendingReason, snapshot = null, etag = null) {
  const tx = (await getDatabase()).transaction(["prefs", "collectionEpochs"], "readwrite");
  const store = tx.objectStore("prefs");
  return commitAfterReads(tx, [store.get("singleton"), tx.objectStore("collectionEpochs").get("sync")], (raw, epoch) => {
    const current = raw?.webdav;
    if (current?.url !== cfg.url || current.username !== cfg.username || current.password !== cfg.password) return "settings";
    const webdav = { ...current, pendingReason };
    if (snapshot) {
      webdav.lastSyncAt = new Date().toISOString();
      webdav.etag = etag;
      webdav.syncedEpoch = snapshot.epoch;
      if (snapshot.epoch !== (epoch?.epoch ?? 0)) webdav.pendingReason = "local_changes";
    }
    store.put({ ...raw, webdav });
    return webdav.pendingReason;
  });
}

/**
 * Basic Authorization header using UTF-8 (curl / RFC 7617).
 * Plain `btoa(user:pass)` is Latin-1 and 401s on hosts like Hetzner Storage Box
 * when the password contains characters such as ß or §.
 * @param {string} username
 * @param {string} password
 * @returns {string}
 */
export function webDavBasicAuthHeader(username, password) {
  const bytes = new TextEncoder().encode(`${username}:${password}`);
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return "Basic " + btoa(binary);
}

/**
 * If-Match uses strong comparison; weak validators (W/"…") never match.
 * @param {string|null|undefined} etag
 * @returns {string}
 */
export function normalizeEtagForIfMatch(etag) {
  const trimmed = (etag ?? "").trim();
  return /^"[^"\x00-\x20\x7f]*"$/.test(trimmed) ? trimmed : "";
}

/** @returns {Record<string, string>|null} */
export function webDavPutPreconditionHeaders(etag, notFound) {
  if (notFound) return { "If-None-Match": "*" };
  const normalized = normalizeEtagForIfMatch(etag);
  return normalized ? { "If-Match": normalized } : null;
}

export function pendingMessage(reason) {
  switch (reason) {
    case "weak_etag": return "待同步。请配置 WebDAV 服务返回强 ETag 后重试。";
    case "missing_etag": return "待同步。请检查服务器 ETag 和跨域响应头暴露配置。";
    case "conflict": return "远端仍在更新，本地更改待同步，请稍后重试。";
    case "invalid": return "远端文档格式错误，请检查文件后重试。";
    case "settings": return "同步配置已更新，请重新同步。";
    case "local_changes": return "有新的本地更改待同步。";
    case "storage": return "无法合并本地数据，请检查存储空间和文档格式。";
    default: return "同步未完成，请检查网络和服务器后重试。";
  }
}

export async function syncWebDavNow() {
  const cfg = await loadWebDavSettings();
  cfg.url = normalizeWebDavUrl(cfg.url);
  if (!cfg.url || !cfg.username || !cfg.password) return { ok: false, message: "请先配置 WebDAV。" };
  const auth = webDavBasicAuthHeader(cfg.username, cfg.password);
  const db = await getDatabase();
  async function pending(reason, detail = "") {
    await recordExchange(cfg, reason);
    return { ok: false, message: pendingMessage(reason) + detail };
  }
  for (let attempt = 0; attempt < 3; attempt++) {
    let remote, text;
    try {
      remote = await fetch(cfg.url, { cache: "no-store", headers: { Authorization: auth } });
      if (remote.ok) text = await remote.text();
    } catch { return pending("network"); }
    const missing = remote.status === 404;
    if (!missing && !remote.ok) return pending("get", " HTTP " + remote.status);
    const etag = remote.headers.get("ETag");
    const condition = webDavPutPreconditionHeaders(etag, missing);
    if (!condition) return pending(etag?.trim() ? "weak_etag" : "missing_etag");
    let snapshot;
    if (missing) {
      snapshot = await readSyncSnapshot(db);
    } else {
      let incoming;
      try { incoming = parseSyncDocument(JSON.parse(text)); }
      catch { return pending("invalid"); }
      try { snapshot = await mergeRemoteSyncDocument(db, incoming); }
      catch { return pending("storage"); }
    }
    let put;
    try {
      put = await fetch(cfg.url, {
        method: "PUT",
        headers: { Authorization: auth, "Content-Type": "application/json; charset=utf-8", ...condition },
        body: JSON.stringify(snapshot.document),
      });
    } catch { return pending("network"); }
    if (put.status === 412) continue;
    if (!put.ok) return pending("put", " HTTP " + put.status);
    const reason = await recordExchange(cfg, null, snapshot, put.headers.get("ETag"));
    return { ok: !reason, message: reason ? pendingMessage(reason) : "已同步到 WebDAV。" };
  }
  return pending("conflict");
}

/**
 * Local calendar day yyyy-MM-dd.
 * @param {Date} [d]
 * @returns {string}
 */
export function localCalendarDay(d = new Date()) {
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

/**
 * Mirrors Android shouldAutoSyncWebDav.
 * @param {{ enabled: boolean, configured: boolean, today: string, lastSyncAt: string|null, lastAutoSyncDay: string|null }} args
 * @returns {boolean}
 */
export function shouldAutoSyncWebDav({ enabled, configured, today, lastSyncAt, lastAutoSyncDay }) {
  if (!enabled || !configured) return false;
  if (lastAutoSyncDay === today) return false;
  if (lastSyncAt) {
    const last = new Date(lastSyncAt);
    if (!Number.isNaN(last.getTime()) && localCalendarDay(last) === today) return false;
  }
  return true;
}

/**
 * Opt-in auto-sync: at most once per local calendar day when WebDAV is configured.
 * @returns {Promise<{ ok: boolean, message: string }|null>} null when skipped
 */
export async function maybeAutoSyncWebDav() {
  const cfg = await loadWebDavSettings();
  cfg.url = normalizeWebDavUrl(cfg.url);
  const today = localCalendarDay();
  if (
    !shouldAutoSyncWebDav({
      enabled: cfg.autoSync,
      configured: Boolean(cfg.url && cfg.username && cfg.password),
      today,
      lastSyncAt: cfg.lastSyncAt,
      lastAutoSyncDay: cfg.autoSyncDay,
    })
  ) {
    return null;
  }
  await saveWebDavSettings({ ...cfg, autoSyncDay: today });
  return syncWebDavNow();
}
