(() => {
  "use strict";
  if (window.top !== window) return;
  const host = () => window.__TARELKA_HOST__;
  const note = (message) => {
    const box = document.createElement("div");
    box.setAttribute("role", "status");
    box.textContent = message;
    Object.assign(box.style, { position: "fixed", zIndex: "99999", bottom: "1.25rem", left: "1rem",
      right: "1rem", padding: "0.85rem", color: "white", background: "#263c2d", borderRadius: "0.65rem" });
    document.body.append(box);
    setTimeout(() => box.remove(), 4500);
  };
  function chooseSource() {
    if (!host().capturePhoto) return Promise.resolve("pickPhoto");
    return new Promise(resolve => {
      const dialog = document.createElement("dialog");
      dialog.setAttribute("aria-label", "Choose a photo source");
      const heading = document.createElement("p");
      heading.textContent = "Add photo";
      dialog.append(heading);
      for (const [label, value] of [["Camera", "capturePhoto"], ["Gallery", "pickPhoto"], ["Cancel", ""]]) {
        const button = document.createElement("button");
        button.type = "button";
        button.textContent = label;
        button.style.cssText = "padding:.7rem;margin:.2rem;font:inherit";
        button.onclick = () => dialog.close(value);
        dialog.append(button);
      }
      dialog.addEventListener("close", () => { const selected = dialog.returnValue; dialog.remove(); resolve(selected); }, {once:true});
      document.body.append(dialog);
      dialog.showModal();
    });
  }
  let picking = false;
  document.addEventListener("click", async event => {
    const input = event.target;
    if (!(input instanceof HTMLInputElement) || input.type !== "file" || !input.accept.includes("image/")) return;
    event.preventDefault();
    if (picking) return;
    picking = true;
    try {
      const method = await chooseSource();
      if (!method || !input.isConnected) return;
      const photo = await host()[method]();
      if (!photo || !input.isConnected) return;
      const suffix = { "image/jpeg":"jpg", "image/png":"png", "image/webp":"webp" }[photo.mimeType];
      if (!suffix) throw new Error("Unknown photo format");
      const binary = atob(photo.base64);
      const bytes = Uint8Array.from(binary, ch => ch.charCodeAt(0));
      const files = new DataTransfer();
      files.items.add(new File([bytes], "photo." + suffix, {type: photo.mimeType}));
      input.files = files.files;
      input.dispatchEvent(new Event("change", {bubbles:true}));
    } catch (error) {
      note(error.message || "Could not open photo");
    } finally { picking = false; }
  }, true);

  const blobs = new Map();
  const makeUrl = URL.createObjectURL.bind(URL);
  const revokeUrl = URL.revokeObjectURL.bind(URL);
  URL.createObjectURL = value => {
    const url = makeUrl(value);
    if (value instanceof Blob && /^(application\/(x-ndjson|json))(;|$)/i.test(value.type)) blobs.set(url, value);
    return url;
  };
  URL.revokeObjectURL = url => { blobs.delete(url); return revokeUrl(url); };
  const anchorClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function() {
    const blob = blobs.get(this.href);
    const name = this.download;
    if (!(blob && ["plate-core.jsonl", "plate-storage-backup.json", "tarelka-core.jsonl", "tarelka-storage-backup.json"].includes(name))) {
      return anchorClick.call(this);
    }
    blob.text().then(value => host().saveDocument(name, value))
      .then(() => note("File saved")).catch(() => note("File could not be saved"));
  };

  if (host().dictateMeal) {
    class LocalSpeech {
      start() {
        this.abort();
        const controller = new AbortController();
        this.controller = controller;
        host().dictateMeal({locale: "en", signal: controller.signal})
          .then(text => { if (!controller.signal.aborted && text) this.onresult?.({resultIndex:0, results:[[{transcript:text}]]}); })
          .catch(() => { if (!controller.signal.aborted) this.onerror?.(); })
          .finally(() => { if (this.controller === controller) { this.controller = null; this.onend?.(); } });
      }
      abort() { this.controller?.abort(); this.controller = null; }
      stop() { if (this.controller) { this.abort(); this.onend?.(); } }
    }
    window.SpeechRecognition = LocalSpeech;
  } else {
    window.SpeechRecognition = undefined;
    window.webkitSpeechRecognition = undefined;
  }
})();
