// Android IMEs deliver text through input/composition, often without a printable keydown.
(() => {
  const localOrigin = "https://typing.mcc.invalid";
  const entry = document.querySelector("#typing-entry");
  const field = entry.querySelector("input");
  const root = document.querySelector("#root");
  const sentinel = "\u200b";
  let previous = sentinel;
  let channel = null;
  let pending = null;
  let page = null;
  field.value = sentinel;

  function typed(key) {
    window.dispatchEvent(new KeyboardEvent("keydown", {key, bubbles: true, cancelable: true}));
  }

  function placeCaretAtEnd() {
    field.setSelectionRange(field.value.length, field.value.length);
  }
  field.addEventListener("focus", placeCaretAtEnd);
  field.addEventListener("pointerup", placeCaretAtEnd);
  field.addEventListener("keydown", event => {
    if (event.key.length === 1 || event.key === "Backspace" || event.key === "Unidentified" || event.isComposing) {
      event.stopPropagation();
    }
    if (event.key === "Enter") {
      event.preventDefault();
      field.blur();
    }
  });
  field.addEventListener("beforeinput", event => {
    if (["insertFromPaste", "insertFromDrop"].includes(event.inputType)) event.preventDefault();
  });
  field.addEventListener("paste", event => event.preventDefault());
  field.addEventListener("drop", event => event.preventDefault());
  field.addEventListener("input", () => {
    const old = Array.from(previous);
    const next = Array.from(field.value);
    let common = 0;
    while (common < old.length && common < next.length && old[common] === next[common]) common++;
    for (let i = common; i < old.length; i++) typed("Backspace");
    for (const char of next.slice(common)) if (char !== sentinel) typed(char);
    if (!field.value) field.value = sentinel;
    previous = field.value;
  });

  // One port is delivered by the local WebView to this exact main-frame origin.
  window.addEventListener("message", event => {
    if (channel || event.data !== "mcc-typing-port" || !event.ports.length || location.origin !== localOrigin) return;
    channel = event.ports[0];
    channel.onmessage = event => {
      if (!pending) return;
      const reply = JSON.parse(event.data);
      const done = pending;
      pending = null;
      if (reply.error) done.reject(new Error(reply.error));
      else done.resolve(reply.name || null);
    };
    sync();
  });

  // Called at the desktop bundle's exportFile boundary. JSON/CSV are produced by the original exporter.
  window.mccTypingExport = (format, content) => new Promise((resolve, reject) => {
    if (!channel || pending || !["json", "csv"].includes(format)) {
      reject(new Error("Export is currently unavailable"));
      return;
    }
    pending = {resolve, reject};
    try {
      channel.postMessage(JSON.stringify({kind: "export", format, content}));
    } catch (error) {
      pending = null;
      reject(error);
    }
  });

  function dialog() {
    return document.querySelector('[role="dialog"], [role="alertdialog"]');
  }

  function sync() {
    const route = location.hash.slice(1) || "/";
    if (page !== route) {
      page = route;
      field.value = previous = sentinel;
    }
    const show = !dialog() && (root.querySelector(".typing-stage") ||
      (root.querySelector(".game-page") && !root.querySelector(".game-start")));
    if (!show && document.activeElement === field) field.blur();
    entry.hidden = !show;
    const back = route !== "/" || Boolean(dialog());
    if (channel && channel.lastBack !== back) {
      channel.lastBack = back;
      channel.postMessage(JSON.stringify({kind: "back", enabled: back}));
    }
  }

  window.mccTypingBack = () => {
    if (dialog()) {
      document.dispatchEvent(new KeyboardEvent("keydown", {key: "Escape", bubbles: true, cancelable: true}));
    } else if (history.state && history.state.idx > 0) {
      history.back();
    } else {
      location.hash = "/";
    }
  };

  document.addEventListener("click", event => {
    if (event.target instanceof Element && event.target.closest(".typing-stage") && !entry.hidden) field.focus();
  });
  new MutationObserver(sync).observe(document.body, {subtree: true, childList: true});
  window.addEventListener("hashchange", sync);
  sync();
})();