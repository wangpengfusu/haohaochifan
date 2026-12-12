// Minimal Promise wrapper around IndexedDB — original implementation
// (not a copy of any third-party package), covering only what db.js needs:
// open with versioned upgrade, and promise-ified transactions/stores.

/**
 * @param {string} name
 * @param {number} version
 * @param {(db: IDBDatabase, oldVersion: number, newVersion: number, tx: IDBTransaction) => void} upgrade
 * @returns {Promise<IDBDatabase>}
 */
export function openDB(name, version, upgrade) {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(name, version);
    let blocked = false;
    req.onupgradeneeded = (event) => {
      upgrade(req.result, event.oldVersion, event.newVersion ?? version, req.transaction);
    };
    req.onsuccess = () => {
      if (blocked) { req.result.close(); return; }
      req.result.onversionchange = () => req.result.close();
      resolve(req.result);
    };
    req.onerror = () => reject(req.error);
    req.onblocked = () => {
      blocked = true;
      reject(new DOMException("请关闭其他好好吃饭页面，再刷新此页完成数据升级。", "UpgradeBlockedError"));
    };
  });
}

/** @param {IDBRequest} req */
function wrapRequest(req) {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

/** @param {IDBTransaction} tx */
export function wrapTransaction(tx) {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve(undefined);
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error ?? new Error("transaction aborted"));
  });
}

export class Store {
  /** @param {IDBDatabase} db @param {string} name */
  constructor(db, name) {
    this.db = db;
    this.name = name;
  }

  /** @param {any} value */
  put(value) {
    const tx = this.db.transaction(this.name, "readwrite");
    tx.objectStore(this.name).put(value);
    return wrapTransaction(tx);
  }

  /** @param {IDBValidKey} key @param {(current: any) => any} change */
  update(key, change) {
    const tx = this.db.transaction(this.name, "readwrite");
    const os = tx.objectStore(this.name);
    const read = os.get(key);
    let value, failure;
    read.onsuccess = () => {
      try {
        value = change(read.result);
        os.put(value);
      } catch (error) {
        failure = error;
        tx.abort();
      }
    };
    return wrapTransaction(tx).then(() => value, error => { throw failure ?? error; });
  }

  /** Bulk put in a single readwrite transaction (demo seeding). */
  putAll(values) {
    const tx = this.db.transaction(this.name, "readwrite");
    const os = tx.objectStore(this.name);
    for (const value of values) os.put(value);
    return wrapTransaction(tx);
  }

  /** @param {IDBValidKey} key */
  delete(key) {
    const tx = this.db.transaction(this.name, "readwrite");
    tx.objectStore(this.name).delete(key);
    return wrapTransaction(tx);
  }

  /** @param {IDBValidKey} key */
  async get(key) {
    const tx = this.db.transaction(this.name, "readonly");
    return wrapRequest(tx.objectStore(this.name).get(key));
  }

  async getAll() {
    const tx = this.db.transaction(this.name, "readonly");
    return wrapRequest(tx.objectStore(this.name).getAll());
  }

  /** @param {string} indexName @param {IDBValidKey|IDBKeyRange} query */
  async getAllFromIndex(indexName, query) {
    const tx = this.db.transaction(this.name, "readonly");
    return wrapRequest(tx.objectStore(this.name).index(indexName).getAll(query));
  }

  async clear() {
    const tx = this.db.transaction(this.name, "readwrite");
    tx.objectStore(this.name).clear();
    return wrapTransaction(tx);
  }
}

/**
 * Queue reads synchronously. The last success callback can still issue writes.
 * @template T
 * @param {IDBTransaction} tx
 * @param {IDBRequest[]} reads
 * @param {(...values: any[]) => T} apply
 * @returns {Promise<T>}
 */
export function commitAfterReads(tx, reads, apply) {
  return new Promise((resolve, reject) => {
    let result, failure;
    tx.onabort = () => reject(failure ?? tx.error ?? new Error("事务已中止，请重试。"));
    tx.oncomplete = () => resolve(result);
    reads.at(-1).onsuccess = () => {
      try {
        result = apply(...reads.map(request => request.result));
      } catch (error) {
        failure = error;
        tx.abort();
      }
    };
  });
}
