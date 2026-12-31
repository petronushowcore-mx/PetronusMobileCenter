"use strict";

const LIMIT_FILE = 16 * 1024 * 1024;
const LIMIT_STATE = 48 * 1024 * 1024;

async function json(path) {
  const response = await fetch(path);
  if (!response.ok) throw Error("Could not read " + path);
  return response.json();
}

function openStore() {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open("mcc-project-files", 1);
    req.onupgradeneeded = () => req.result.createObjectStore("workspaces");
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

function readState(db, id) {
  return new Promise((resolve, reject) => {
    const req = db.transaction("workspaces").objectStore("workspaces").get(id);
    req.onsuccess = () => resolve(req.result || {version: 0, files: []});
    req.onerror = () => reject(req.error);
  });
}

function commitState(db, id, revision, files) {
  return new Promise((resolve, reject) => {
    const tx = db.transaction("workspaces", "readwrite");
    const store = tx.objectStore("workspaces");
    const check = store.get(id);
    let stale = false;
    check.onsuccess = () => {
      if ((check.result?.version || 0) !== revision) {
        stale = true;
        tx.abort();
      } else {
        store.put({version: revision + 1, files}, id);
      }
    };
    tx.oncomplete = resolve;
    tx.onabort = () => reject(Error(stale ? "Project data changed. Reopen this action." : "Could not save project data on this device."));
    tx.onerror = () => reject(tx.error);
  });
}

function gather(fs, dir, files = [], sizes = {total: 0}) {
  for (const name of fs.readdir(dir)) {
    if (name === "." || name === ".." || (dir === "/work" && name === "uploads")) continue;
    const path = dir + "/" + name;
    const stat = fs.lstat(path);
    if (fs.isDir(stat.mode)) {
      gather(fs, path, files, sizes);
    } else if (fs.isFile(stat.mode)) {
      sizes.total += stat.size;
      if (sizes.total > LIMIT_STATE) throw Error("Project storage exceeds 48 MiB.");
      files.push({path, bytes: fs.readFile(path)});
    }
  }
  return files;
}

const runModule = `
import contextlib, io, os, runpy, sys, traceback
out, errors = io.StringIO(), io.StringIO()
sys.path.insert(0, "/program")
os.chdir("/work")
sys.argv = [entry_name] + list(arguments_js.to_py())
with contextlib.redirect_stdout(out), contextlib.redirect_stderr(errors):
    result_code = 0
    try:
        runpy.run_module(entry_name, run_name="__main__", alter_sys=True)
    except SystemExit as exc:
        result_code = exc.code or 0
    except Exception:
        result_code = 1
        traceback.print_exc(file=errors)
`;

self.onmessage = async ({data}) => {
  let db;
  try {
    const id = data.id;
    const [catalog, sources] = await Promise.all([json("catalog.json"), json("sources.json")]);
    if (!Object.hasOwn(catalog, id) || !Object.hasOwn(sources, id)) throw Error("Unknown project");
    const action = catalog[id].actions[data.index];
    if (!action) throw Error("Unknown action");
    importScripts("runtime/pyodide.js");
    const py = await loadPyodide({indexURL: new URL("runtime/", self.location.href).href});
    await py.loadPackage(["sqlite3", "tzdata", "ssl", "hashlib"]);
    const fs = py.FS;
    fs.mkdirTree("/program");
    fs.mkdirTree("/work/uploads");
    await Promise.all(sources[id].map(async name => {
      const response = await fetch("code/" + id + "/" + name);
      if (!response.ok) throw Error("Could not open " + name);
      const path = "/program/" + name;
      fs.mkdirTree(path.slice(0, path.lastIndexOf("/")));
      fs.writeFile(path, new Uint8Array(await response.arrayBuffer()));
    }));
    db = await openStore();
    const snapshot = await readState(db, id);
    for (const file of snapshot.files) {
      fs.mkdirTree(file.path.slice(0, file.path.lastIndexOf("/")));
      fs.writeFile(file.path, file.bytes);
    }
    fs.mkdirTree("/work/data");
    fs.mkdirTree("/work/exports");
    fs.mkdirTree("/work/var");
    const values = {};
    for (const field of action.fields) {
      const value = data.fields[field.id];
      if (value == null || value === "") {
        if (field.optional) continue;
        throw Error("Fill in “" + field.label + "”");
      }
      if (field.type === "file") {
        if (!(value instanceof File) || value.size > LIMIT_FILE) throw Error("Choose a file up to 16 MiB");
        const suffix = value.name.match(/\.[A-Za-z0-9]{1,10}$/)?.[0] || "";
        const path = "uploads/" + crypto.randomUUID() + suffix;
        fs.writeFile("/work/" + path, new Uint8Array(await value.arrayBuffer()));
        values[field.id] = path;
      } else {
        values[field.id] = String(value);
      }
    }
    const args = [];
    for (const template of action.argv) {
      if (!template.startsWith("$")) {
        args.push(template);
      } else {
        const value = values[template.slice(1)];
        if (value !== undefined) args.push(value);
        else if (args.at(-1)?.startsWith("--")) args.pop();
      }
    }
    py.globals.set("entry_name", catalog[id].entry);
    py.globals.set("arguments_js", args);
    await py.runPythonAsync(runModule);
    const code = py.globals.get("result_code");
    const output = py.runPython("out.getvalue()");
    const diagnostic = py.runPython("errors.getvalue()");
    if (code !== 0) throw Error(diagnostic.trim() || output.trim() || "Action failed");
    let download;
    if (action.outputFile) {
      const bytes = fs.readFile("/work/" + action.outputFile);
      if (bytes.length > LIMIT_FILE) throw Error("Output exceeds 16 MiB");
      download = {name: action.outputFile.split("/").pop(), bytes};
    }
    await commitState(db, id, snapshot.version, gather(fs, "/work"));
    self.postMessage({ok: true, output, diagnostic, download});
  } catch (e) {
    self.postMessage({ok: false, error: String(e.message || e)});
  } finally {
    db?.close();
    self.close();
  }
};
