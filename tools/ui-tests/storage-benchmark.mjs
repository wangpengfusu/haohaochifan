import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { cp, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir, platform, release, arch, cpus, totalmem } from "node:os";
import { dirname, join, resolve } from "node:path";
import { parseArgs } from "node:util";
import { withBrowser } from "./browser.mjs";

const root = resolve(import.meta.dirname, "../..");
const { values } = parseArgs({ options: { output: { type: "string" } } });
assert.ok(values.output, "Provide --output with a new JSON path outside the repository");
const output = resolve(values.output);
assert.ok(output !== root && !output.startsWith(root + "/"), "Reports belong outside source");
const head = () => execFileSync("git", ["--no-pager", "rev-parse", "HEAD"], { cwd: root, encoding: "utf8" }).trim();
const sourceSha = head();
const fingerprint = () => execFileSync("python3", ["-c",
  "import runpy; print(runpy.run_path('scripts/verify.py')['fingerprint']())"],
{ cwd: root, encoding: "utf8" }).trim();
const before = fingerprint();
const report = {
  sourceSha, worktreeFingerprint: before, startedAt: new Date().toISOString(),
  environment: { platform: platform(), release: release(), arch: arch(), cpu: cpus()[0]?.model,
    logicalCpus: cpus().length, memoryBytes: totalmem(), node: process.version },
  scope: "Desktop Chrome IndexedDB. Cold measurements reopen a page and connection with warm OS caches.",
  datasets: [],
};
const site = await mkdtemp(join(tmpdir(), "hhf-storage-benchmark-"));

async function benchmark(count) {
  const modulesAt = performance.now();
  const { foodEntries, prefs } = await import("./src/lib/db.js");
  const { buildEvidence, evidenceWindow } = await import("./src/features/coach/evidence.js");
  const { shiftDate } = await import("./src/lib/date.js");
  const { buildLocalSyncDocument } = await import("./src/lib/sync.js");
  const modulesMs = performance.now() - modulesAt;
  const longTasks = [];
  const observer = new PerformanceObserver(list => longTasks.push(...list.getEntries().map(entry => entry.duration)));
  observer.observe({ type: "longtask" });
  const baseDay = Date.parse("2016-01-01T00:00:00Z");
  const sample = index => ({
    id: "benchmark-" + index, name: "Synthetic meal " + index,
    date: new Date(baseDay + (index % 3650) * 86400000).toISOString().slice(0, 10),
    time: "12:00", mealType: "lunch", calories: 120, proteinG: 5, carbsG: 10, fatG: 3, source: "manual",
  });
  const metrics = {};
  async function measure(name, repetitions, work) {
    const samplesMs = [];
    for (let index = 0; index < repetitions; index++) {
      const start = performance.now();
      await work(index);
      samplesMs.push(performance.now() - start);
    }
    metrics[name] = samplesMs;
  }
  const seededAt = performance.now();
  for (let offset = 0; offset < count; offset += 1000) {
    await foodEntries.putAll(Array.from({ length: Math.min(1000, count - offset) }, (_, i) => sample(offset + i)));
  }
  const seedMs = performance.now() - seededAt;
  const row = sample(count - 1);
  await measure("readById", 20, async () => {
    const result = await foodEntries.readVersioned(row.id);
    if (result.entry.id !== row.id) throw new Error("Read by ID failed");
  });
  await measure("readDate", 20, async () => {
    if (!(await foodEntries.byDate(row.date)).length) throw new Error("Date query failed");
  });
  await measure("readWeek", 20, async () => {
    const day = Date.parse(row.date);
    await Promise.all(Array.from({ length: 7 }, (_, i) =>
      foodEntries.byDate(new Date(day - i * 86400000).toISOString().slice(0, 10))));
  });
  const week = evidenceWindow("weekly review", row.date);
  await measure("indexedWeek", 20, async () => {
    const rows = await foodEntries.between(week.fromDate, shiftDate(week.toDateExclusive, -1));
    if (!rows.some(entry => entry.id === row.id)) throw new Error("Indexed week dropped target");
  });
  await measure("coachHistory", 20, async () => {
    const [meals, schedule] = await Promise.all([
      foodEntries.between(shiftDate(row.date, -30), row.date), prefs.schedule(),
    ]);
    const evidence = buildEvidence(week, meals, schedule, [], []);
    if (evidence.days.length !== 7 || evidence.days.at(-1).loggedKcal < 120) throw new Error("Missing evidence");
  });
  await measure("saveOne", 20, index => foodEntries.put({ ...row, name: "Updated " + index }));
  await measure("saveBatch20", 20, index => foodEntries.putAll(
    Array.from({ length: 20 }, (_, i) => ({ ...sample(i), name: "Batch " + index + " " + i }))));
  let exportBytes = 0;
  let sampledHeapHighWaterBytes = performance.memory?.usedJSHeapSize ?? null;
  await measure("exportDocument", 20, async () => {
    const document = await buildLocalSyncDocument();
    if (document.food_entries.length !== count) throw new Error("Export record count mismatch");
    exportBytes = new TextEncoder().encode(JSON.stringify(document)).length;
    if (performance.memory) sampledHeapHighWaterBytes = Math.max(sampledHeapHighWaterBytes, performance.memory.usedJSHeapSize);
  });
  longTasks.push(...observer.takeRecords().map(entry => entry.duration));
  observer.disconnect();
  return { count, seedMs, metrics, modulesMs, longTasks, exportBytes, sampledHeapHighWaterBytes,
    storage: await navigator.storage.estimate(), coldDate: row.date, userAgent: navigator.userAgent };
}

async function coldQuery(date) {
  const start = performance.now();
  const { foodEntries } = await import("./src/lib/db.js");
  const rows = await foodEntries.byDate(date);
  if (!rows.length) throw new Error("Cold read lost records");
  return performance.now() - start;
}

async function prepareLegacy(count) {
  const open = indexedDB.open("chompass-pwa", 10);
  const names = ["foodEntries", "weights", "bodyFat", "measurements", "water", "profile", "keys", "prefs",
    "chat", "favorites", "recipes", "dailyNotes", "nicotine", "caffeine", "goalJournal", "untrackedDays",
    "bodyComposition", "coachMemory"];
  await new Promise((done, fail) => {
    open.onerror = () => fail(open.error);
    open.onupgradeneeded = () => {
      for (const name of names) {
        open.result.createObjectStore(name, { keyPath: ["goalJournal", "untrackedDays"].includes(name) ? "date" : "id" })
          .createIndex("date", "date");
      }
    };
    open.onsuccess = done;
  });
  const db = open.result;
  try {
    const tx = db.transaction("foodEntries", "readwrite");
    const complete = new Promise((done, fail) => {
      tx.oncomplete = done;
      tx.onabort = () => fail(tx.error);
      tx.onerror = () => fail(tx.error);
    });
    for (let i = 0; i < count; i++) tx.objectStore("foodEntries").put({
      id: "legacy-" + i, name: "Synthetic legacy meal", date: "2026-01-01", time: "12:00",
      calories: 120, proteinG: 5, carbsG: 10, fatG: 3, source: "manual",
    });
    await complete;
  } finally { db.close(); }
}

async function migrateLegacy(count) {
  const start = performance.now();
  const { foodEntries, rawStore } = await import("./src/lib/db.js");
  const rows = await foodEntries.all();
  const marker = await (await rawStore("migrationState")).get("sync-v11");
  if (rows.length !== count || marker.recovered !== count) throw new Error("Migration count mismatch");
  return performance.now() - start;
}

function summarize(samplesMs) {
  const ordered = [...samplesMs].sort((a, b) => a - b);
  const percentile = fraction => ordered[Math.ceil(ordered.length * fraction) - 1];
  return { samplesMs, p50Ms: percentile(0.5), p95Ms: percentile(0.95) };
}

try {
  await cp(join(root, "web/app"), site, { recursive: true });
  await writeFile(join(site, "benchmark.html"), "<!doctype html><title>Storage benchmark</title>");
  await withBrowser(async ({ address, call, js }) => {
    report.environment.browser = await call("Browser.getVersion");
    async function page() {
      const url = address + "/benchmark.html?run=" + crypto.randomUUID();
      await call("Page.navigate", { url });
      for (let i = 0; i < 250; i++) {
        try {
          if (await js("location.href === " + JSON.stringify(url) +
            " && document.title === 'Storage benchmark' && document.readyState === 'complete'")) return;
        } catch (error) {
          if (!/context.*destroyed|Cannot find context|Inspected target navigated/i.test(error.message)) throw error;
        }
        await new Promise(done => setTimeout(done, 20));
      }
      throw new Error("Benchmark page timed out");
    }
    async function reset() {
      await call("Page.navigate", { url: "about:blank" });
      await call("Storage.clearDataForOrigin", { origin: address, storageTypes: "all" });
      await page();
    }
    const evaluate = (fn, input) => js("(" + fn.toString() + ")(" + JSON.stringify(input) + ")");
    for (const count of [1000, 10000, 100000]) {
      await reset();
      const result = await evaluate(benchmark, count);
      const cold = [];
      for (let i = 0; i < 20; i++) {
        await page();
        cold.push(await evaluate(coldQuery, result.coldDate));
      }
      result.metrics.coldConnectionRead = cold;
      const migration = [];
      for (let i = 0; i < 5; i++) {
        await reset();
        await evaluate(prepareLegacy, count);
        migration.push(await evaluate(migrateLegacy, count));
      }
      result.metrics.v10MigrationAndFullRead = migration;
      result.metrics = Object.fromEntries(Object.entries(result.metrics).map(([name, samples]) => [name, summarize(samples)]));
      report.datasets.push(result);
      console.log(JSON.stringify({ count, seedMs: result.seedMs,
        metrics: Object.fromEntries(Object.entries(result.metrics).map(([name, value]) => [name, { p50Ms: value.p50Ms, p95Ms: value.p95Ms }])) }));
    }
  }, site);
  report.status = "passed";
} catch (error) {
  report.status = "failed";
  report.error = error.stack;
  process.exitCode = 1;
} finally {
  await rm(site, { recursive: true, force: true });
  report.completedAt = new Date().toISOString();
  report.worktreeFingerprintAfter = fingerprint();
  report.sourceStable = before === report.worktreeFingerprintAfter && sourceSha === head();
  if (!report.sourceStable) { report.status = "failed"; process.exitCode = 1; }
  await mkdir(dirname(output), { recursive: true });
  await writeFile(output, JSON.stringify(report, null, 2) + "\n", { flag: "wx" });
  console.log(output);
}
