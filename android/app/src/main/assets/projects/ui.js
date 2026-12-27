"use strict";

const id = new URL(location.href).searchParams.get("project");
const byId = name => document.getElementById(name);
const elements = new Map();
let model, selected, running, download, worker;

function message(text, isError = false) {
  byId("status").textContent = text;
  byId("status").classList.toggle("error", isError);
}
window.exportStatus = text => message(text);
const keyLabels = {title:"Name", id:"ID", status:"Status", due_at:"Due", name:"Name", amount:"Amount",
  category:"Category", count:"Count", records:"Records", output:"File", date:"Date", type:"Type", description:"Description"};
function resultView(value, depth = 0) {
  if (value === null || typeof value !== "object") {
    const span = document.createElement("span");
    span.textContent = value == null ? "—" : String(value);
    return span;
  }
  const box = document.createElement("div");
  const entries = Object.entries(value);
  if (!entries.length) { box.textContent = Array.isArray(value) ? "Empty list" : "No records"; return box; }
  for (const [k,v] of entries.slice(0,100)) {
    const row = document.createElement("div");
    row.className = "record";
    const nested = v !== null && typeof v === "object";
    if (nested) {
      const details = document.createElement("details");
      const summary = document.createElement("summary");
      summary.textContent = Array.isArray(value) ? (v.title || v.name || "Record " + (Number(k)+1)) : (keyLabels[k] || k);
      details.append(summary);
      details.open = depth === 0 && entries.length === 1;
      const expand = () => { if (details.open && details.children.length === 1) details.append(resultView(v, depth+1)); };
      details.addEventListener("toggle", expand); expand();
      row.append(details);
    } else {
      const label = document.createElement("div");
      label.className = "key";
      label.textContent = Array.isArray(value) ? "#" + (Number(k)+1) : (keyLabels[k] || k);
      row.append(label,resultView(v,depth+1));
    }
    box.append(row);
  }
  if (entries.length > 100) {
    const rest = document.createElement("p");
    rest.textContent = "Showing 100 of " + entries.length;
    box.append(rest);
  }
  return box;
}

function renderAction(index) {
  selected = index;
  const action = model.actions[index];
  byId("menu").hidden = true; byId("detail").hidden = false;
  byId("title").textContent = action.title;
  byId("outputPanel").hidden = true; byId("save").hidden = true; download = null;
  message(""); elements.clear();
  const group = byId("fields"); group.replaceChildren();
  for (const field of action.fields) {
    const label = document.createElement("label");
    label.append(document.createTextNode(field.label + (field.optional ? " (optional)" : "")));
    const input = document.createElement(field.type === "select" ? "select" : field.type === "textarea" ? "textarea" : "input");
    if (field.type === "select") {
      for (const option of field.options) {
        const node = document.createElement("option"); node.value = option; node.textContent = option; input.append(node);
      }
    } else if (input.tagName === "INPUT") {
      input.type = field.type;
      if (field.type === "number") input.step = "any";
      if (field.type === "file" && field.accept) input.accept = field.accept;
    }
    input.name = field.id; input.required = !field.optional;
    if (field.default !== undefined && field.type !== "file") input.value = field.default;
    label.append(input); group.append(label); elements.set(field.id, input);
  }
  window.scrollTo(0,0);
}

function showMenu() {
  if (running) return;
  byId("menu").hidden = false; byId("detail").hidden = true;
  download = null; window.scrollTo(0,0);
}
byId("back").onclick = showMenu;

byId("operation").onsubmit = event => {
  event.preventDefault();
  if (running) return;
  const fields = {};
  for (const [name,input] of elements) fields[name] = input.type === "file" ? input.files[0] : input.value;
  byId("run").disabled = byId("back").disabled = true;
  byId("outputPanel").hidden = true;
  download = null; running = true; message("Running on this device…");
  function finish() { running = false; byId("run").disabled = byId("back").disabled = false; worker?.terminate(); worker = null; }
  try {
    worker = new Worker("worker.js");
    worker.onmessage = ({data}) => {
      finish();
      if (!data.ok) { message(data.error, true); return; }
      message(data.diagnostic || "Done");
      const box = byId("output"); box.replaceChildren();
      if (data.output.trim()) {
        try { box.append(resultView(JSON.parse(data.output))); }
        catch { const pre = document.createElement("pre"); pre.textContent = data.output; box.append(pre); }
      }
      download = data.download;
      byId("save").hidden = !download;
      byId("outputPanel").hidden = !box.childNodes.length && !download;
    };
    worker.onerror = event => {finish(); message(event.message || "Could not start the local module",true);};
    worker.postMessage({id, index: selected, fields});
  } catch (e) { finish(); message(e.message, true); }
};
byId("save").onclick = () => {
  if (!download) return;
  const {name, bytes} = download;
  if (window.ProjectFiles) {
    const chunks = [];
    for(let i=0;i<bytes.length;i+=8192) chunks.push(String.fromCharCode(...bytes.subarray(i,i+8192)));
    window.ProjectFiles.saveFile(name, btoa(chunks.join("")));
  } else {
    const url = URL.createObjectURL(new Blob([bytes]));
    const a = document.createElement("a"); a.href = url; a.download = name; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
};
(async () => {
  const response = await fetch("catalog.json");
  if (!response.ok) throw Error("Could not load projects");
  const catalog = await response.json();
  if (!Object.hasOwn(catalog, id)) throw Error("Project unavailable in this build");
  model = catalog[id];
  document.title = model.title;
  model.actions.forEach((action, index) => {
    const button = document.createElement("button");
    button.type = "button"; button.className = "action"; button.textContent = action.title;
    button.onclick = () => renderAction(index); byId("actions").append(button);
  });
})().catch(err => { byId("startup").textContent = err.message; });
