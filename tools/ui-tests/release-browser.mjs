import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { cp, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { buildRelease } from "../../web/build-release.mjs";
import { withBrowser } from "./browser.mjs";

const root = await mkdtemp(join(tmpdir(), "hhf-releases-"));
const source = join(root, "source");
const server = join(root, "server");
const live = join(server, "app");
const old = join(root, "first");
const next = join(root, "next");
const hash = data => createHash("sha256").update(data).digest("hex");
const modulePath = "src/lib/i18n/catalogs/de.js";

try {
  await cp(resolve(import.meta.dirname, "../../web/app"), source, { recursive: true });
  const first = buildRelease(old, null, source);
  await cp(old, live, { recursive: true });
  // Publish a genuinely different lazy-loaded module under the same app version.
  const changed = (await readFile(join(source, modulePath), "utf8")) + "\nexport const marker = 2;\n";
  await writeFile(join(source, modulePath), changed);
  assert.throws(() => buildRelease(next, old, source), /manifest stale/);
  const inventory = join(source, "offline-manifest.js");
  const original = await readFile(inventory, "utf8");
  const start = original.indexOf("assets: [") + 8;
  const rows = JSON.parse(original.slice(start, original.lastIndexOf("]") + 1));
  Object.assign(rows.find(row => row.url === "./" + modulePath), { sha256: hash(changed), bytes: Buffer.byteLength(changed) });
  const sourceSha = hash(JSON.stringify(rows));
  await writeFile(inventory, original.slice(0, start).replace(/sourceSha: "[a-f0-9]+"/, 'sourceSha: "' + sourceSha + '"') +
    JSON.stringify(rows) + "};\n");
  const second = buildRelease(next, old, source);
  assert.equal(second.previousId, first.buildId);
  assert.notEqual(second.buildId, first.buildId);
  assert.ok(!(await readFile(join(next, "releases", first.buildId, modulePath), "utf8")).includes("export const marker = 2;"));
  const id = 'document.querySelector(\'meta[name="app-build"]\')?.content';
  const lazy = build => 'import("./releases/' + build + '/' + modulePath + '").then(module => module.marker ?? 1)';
  await withBrowser(async ({ address, call, wait, js, newTab, click }) => {
    const url = address + "/app/";
    await call("Network.enable");
    await call("Network.setCacheDisabled", { cacheDisabled: true });
    await call("Page.navigate", { url });
    await wait("!!navigator.serviceWorker.controller && !!document.querySelector('welcome-view button')");
    assert.equal(await js(id), first.buildId);
    const other = await newTab(url);
    try {
      await other.call("Network.enable");
      await other.call("Network.setCacheDisabled", { cacheDisabled: true });
      for (let i = 0; i < 100 && await other.js(id) !== first.buildId; i++) {
        await new Promise(done => setTimeout(done, 50));
      }
      assert.equal(await other.js(id), first.buildId);
      await cp(next, live, { recursive: true });
      await js("navigator.serviceWorker.ready.then(r => r.update()).then(() => true)");
      await wait("navigator.serviceWorker.ready.then(r => !!r.waiting)");
      await click(".update-toast__reload");
      await wait(id + " === " + JSON.stringify(second.buildId));
      const offline = { offline: true, latency: 0, downloadThroughput: 0, uploadThroughput: 0 };
      await other.call("Network.emulateNetworkConditions", offline);
      await call("Network.emulateNetworkConditions", offline);
      await rm(join(live, "releases"), { recursive: true });
      assert.equal(await other.js(id), first.buildId);
      assert.equal(await other.js(lazy(first.buildId)), 1);
      assert.equal(await js(lazy(second.buildId)), 2);
      const start = await js("performance.timeOrigin");
      await call("Page.reload");
      await wait("performance.timeOrigin !== " + start + " && !!document.querySelector('welcome-view button')");
      assert.equal(await js(id), second.buildId);
      console.log("Verified stale asset refusal, deployment under /app/, two offline builds and reload", first, second);
    } finally {
      other.socket.close();
    }
  }, server);
} finally {
  await rm(root, { recursive: true, force: true, maxRetries: 3 });
}
