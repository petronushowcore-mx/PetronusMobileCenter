(() => {
  if (window.top !== window) return;
  let port;
  let sequence = 0;
  const pending = new Map();

  function remove(id) {
    const entry = pending.get(id);
    if (entry) {
      clearTimeout(entry.timer);
      entry.signal?.removeEventListener("abort", entry.abort);
      pending.delete(id);
    }
    return entry;
  }

  window.addEventListener("message", (event) => {
    if (port || event.data !== "mcc-digital-plate-v1" || event.ports.length !== 1) return;
    port = event.ports[0];
    port.onmessage = (response) => {
      let data;
      try { data = JSON.parse(response.data); } catch { return; }
      if (data.type === "capabilities" && typeof data.vision === "boolean") {
        advertise(data.vision, data.journal === true);
        return;
      }
      const entry = remove(data.exportId || data.id);
      if (entry) {
        if (data.ok) entry.resolve(data.value);
        else entry.reject(new Error(data.error || "Unavailable"));
      }
    };
    port.start();
    for (const entry of pending.values()) port.postMessage(entry.request);
  });

  function call(op, locale, signal, image, observation) {
    if (signal?.aborted) return Promise.reject(new DOMException("Aborted", "AbortError"));
    const id = String(++sequence);
    return new Promise((resolve, reject) => {
      const request = JSON.stringify({ id, op, locale, image, observation });
      const cancel = () => {
        if (remove(id) && port) port.postMessage(JSON.stringify({ id, op: "cancel" }));
      };
      const abort = () => { cancel(); reject(new DOMException("Aborted", "AbortError")); };
      const timer = setTimeout(() => { cancel(); reject(new Error("Android operation timed out")); }, 120000);
      pending.set(id, { request, resolve, reject, signal, abort, timer });
      signal?.addEventListener("abort", abort, { once: true });
      if (port) port.postMessage(request);
    });
  }

  const host = { pickPhoto: ({ signal } = {}) => call("gallery", undefined, signal) };
  if (typeof mccPlateProjects !== "undefined" && mccPlateProjects) {
    host.saveDocument = (name, value) => new Promise((resolve, reject) => {
      if (!["plate-core.jsonl", "plate-storage-backup.json", "tarelka-core.jsonl", "tarelka-storage-backup.json"].includes(name) || typeof value !== "string") {
        reject(new Error("Unknown export format")); return;
      }
      const id = String(++sequence);
      const request = ["export", id, name, value].join("\n");
      if (request.length > 8 * 1024 * 1024) { reject(new Error("File is too large")); return; }
      const timer = setTimeout(() => { remove(id); reject(new Error("Save timed out")); }, 120000);
      pending.set(id, { request, resolve, reject, timer });
      if (port) port.postMessage(request);
    });
  }
  if (mccPlateCamera) host.capturePhoto = ({ signal } = {}) => call("photo", undefined, signal);
  if (mccPlateDictation) host.dictateMeal = ({ locale, signal } = {}) => call("dictate", locale, signal);
  function advertise(vision, journal = false) {
    const next = { ...host };
    if (vision) next.describePhoto = ({ image, locale }, { signal } = {}) =>
      call("describe", locale, signal, image);
    if (journal) next.offerJournalObservation = (observation, { signal } = {}) =>
      call("journal", undefined, signal, undefined, observation);
    window.__TARELKA_HOST__ = Object.freeze(next);
    window.dispatchEvent(new Event("tarelka:provider-ready"));
  }
  advertise(false);
})();
