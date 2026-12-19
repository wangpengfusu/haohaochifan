import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { copyFileSync, cpSync, existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const hash = bytes => createHash("sha256").update(bytes).digest("hex");
const read = path => readFileSync(path, "utf8");
const sourceRoot = join(import.meta.dirname, "app");

function copyChecked(from, to, digest) {
  if (hash(readFileSync(from)) !== digest) throw new Error("Asset changed: " + from);
  mkdirSync(dirname(to), { recursive: true });
  copyFileSync(from, to);
}

// Preserve the root URL for installed PWAs, hash navigation and the service worker.
// Relative imports, CSS, images and WASM all stay in the same immutable release.
export function buildRelease(output, previous, source = sourceRoot) {
  const sourceSha = execFileSync("git", ["--no-pager", "rev-parse", "HEAD"], { cwd: import.meta.dirname, encoding: "utf8" }).trim();
  const inventory = read(join(source, "offline-manifest.js"));
  const assets = JSON.parse(inventory.slice(inventory.indexOf("assets: [") + 8, inventory.lastIndexOf("]") + 1));
  const worker = read(join(source, "sw.js"));
  const version = Number(/const DB_VERSION = (\d+);/.exec(read(join(source, "src/lib/db.js")))?.[1]);
  if (!version || hash(JSON.stringify(assets)) !== /sourceSha: "([a-f0-9]+)"/.exec(inventory)?.[1]) {
    throw new Error("Invalid database version or offline manifest");
  }
  const buildId = hash(inventory + worker + sourceSha + read(fileURLToPath(import.meta.url))).slice(0, 20);
  const prefix = "./releases/" + buildId + "/";
  const release = join(output, prefix);
  mkdirSync(release, { recursive: true });
  const deployed = [];
  for (const asset of assets) {
    const path = asset.url.slice(2);
    if (path.split("/").includes("..") || !asset.url.startsWith("./")) throw new Error("Invalid release path");
    const original = join(source, path);
    if (hash(readFileSync(original)) !== asset.sha256) throw new Error("Offline manifest stale: " + path);
    let url = prefix + path;
    if (path === "index.html") {
      url = "./index.html";
      const entry = read(original)
        .replace(/(src|href)="\.\/(?!manifest.json)/g, '$1="' + prefix)
        .replace("<head>", `<head>\n  <meta name="source-sha" content="${sourceSha}">\n  <meta name="app-build" content="${buildId}">`);
      writeFileSync(join(output, path), entry);
      copyFileSync(original, join(release, path));
    } else if (path === "manifest.json") {
      url = "./manifest.json";
      const manifest = JSON.parse(read(original));
      for (const icon of manifest.icons) icon.src = prefix + icon.src;
      writeFileSync(join(output, path), JSON.stringify(manifest));
      copyFileSync(original, join(release, path));
    } else {
      mkdirSync(dirname(join(release, path)), { recursive: true });
      if (path.endsWith(".js") && path.startsWith("src/components/")) {
        writeFileSync(join(release, path), read(original).replaceAll("./icons/luli.png", prefix + "icons/luli.png"));
      } else copyFileSync(original, join(release, path));
    }
    const bytes = readFileSync(join(output, url));
    deployed.push({ ...asset, url, bytes: bytes.length, sha256: hash(bytes) });
  }

  // Only carry the previous build's immutable paths. Earlier open tabs use their ready caches.
  let previousId = null;
  if (previous && existsSync(join(previous, "release.json"))) {
    const prior = JSON.parse(read(join(previous, "release.json")));
    if (!/^[a-f0-9]{20}$/.test(prior.buildId)) throw new Error("Invalid previous release");
    previousId = prior.buildId === buildId ? prior.previousId : prior.buildId;
    if (previousId) {
      if (!/^[a-f0-9]{20}$/.test(previousId)) throw new Error("Invalid retained release");
      const folder = "releases/" + previousId;
      const old = JSON.parse(read(join(previous, folder, "offline-manifest.json")));
      for (const asset of old.assets) {
        if (!asset.url.startsWith("./" + folder + "/")) continue;
        if (asset.url.split("/").includes("..")) throw new Error("Invalid retained asset");
        copyChecked(join(previous, asset.url), join(output, asset.url), asset.sha256);
      }
      for (const path of ["offline-manifest.json", "index.html", "manifest.json"]) {
        copyFileSync(join(previous, folder, path), join(output, folder, path));
      }
    }
  }

  const metadata = { buildId, previousId, sourceSha, schemaVersion: 1, database: { read: [version, version], write: [version, version] } };
  const manifest = JSON.stringify({ ...metadata, assets: deployed });
  writeFileSync(join(output, "release.json"), JSON.stringify(metadata, null, 2));
  writeFileSync(join(release, "offline-manifest.json"), manifest);
  writeFileSync(join(output, "offline-manifest.js"), "self.offlineManifest = " + manifest + ";\n");
  writeFileSync(join(output, "sw.js"), worker.replace('importScripts("./offline-manifest.js");', "self.offlineManifest = " + manifest + ";"));
  // The website demo is a separate page with its own module entry and throwaway database.
  for (const path of ["demo.html", "companion-review.html", "favicon.ico", "src", "css", "icons", "fonts", "vendor"]) {
    cpSync(join(source, path), join(output, path), { recursive: true, filter: path => !path.endsWith("__tests__") });
  }
  return metadata;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (!process.argv[2]) throw new Error("Specify a release output directory");
  console.log(buildRelease(resolve(process.argv[2]), process.argv[3]));
}
