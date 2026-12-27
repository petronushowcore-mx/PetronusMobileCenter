// Prepare the two Vite projects and compare their output with the MCC 55 asset set.
// No package installation, network operations or changes to the source directory.
import { createHash } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { lstatSync, readFileSync, readdirSync, realpathSync, mkdirSync, writeFileSync } from 'node:fs'
import { join, resolve, dirname, relative, isAbsolute, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const source = realpathSync(dirname(fileURLToPath(import.meta.url)))
const [mode, destination] = process.argv.slice(2)
const projects = ['plate', 'core']
const manifest = JSON.parse(readFileSync(join(source, 'web-inputs.json'), 'utf8'))
const digest = data => createHash('sha256').update(data).digest('hex')

function requireMatch(ok, label) {
  if (!ok) throw new Error('Check failed: ' + label)
}

function under(root, name) {
  requireMatch(name.split('/').every(part => /^[a-z0-9_@.-]+$/i.test(part) &&
    part !== '.' && part !== '..'), name)
  return join(root, name)
}

function read(root, name, sha) {
  const file = under(root, name)
  requireMatch(lstatSync(file).isFile() && realpathSync(file) === file, 'regular file ' + name)
  const data = readFileSync(file)
  requireMatch(!sha || digest(data) === sha, 'SHA-256 of ' + name)
  return data
}

function write(root, name, data) {
  const file = under(root, name)
  mkdirSync(dirname(file), { recursive: true })
  requireMatch(realpathSync(dirname(file)) === dirname(file), 'output path ' + name)
  writeFileSync(file, data, { flag: 'wx' })
  read(root, name, digest(data))
}

function paths(root, sub = '') {
  return readdirSync(join(root, sub), { withFileTypes: true }).flatMap(file => {
    const name = sub + file.name
    requireMatch(file.isDirectory() || file.isFile(), name)
    return file.isDirectory() ? paths(root, name + '/') : [name]
  })
}

function sameNames(found, expected) {
  requireMatch(JSON.stringify(found.sort()) === JSON.stringify(Object.keys(expected).sort()),
    'file inventory')
}

function sourceFiles() {
  const files = Object.fromEntries(Object.entries(manifest.inputs)
    .filter(([name]) => !Object.hasOwn(manifest.ocr, name)))
  sameNames(projects.flatMap(app => paths(join(source, app)).map(f => app + '/' + f)), files)
  for (const [name, sha] of Object.entries(files)) read(source, name, sha)
  console.log('Verified source files:', Object.keys(files).length)
}

function dependencies(work) {
  if (process.env.NODE_PATH) throw new Error('Use an environment without NODE_PATH')
  const modules = join(work, 'node_modules')
  const lock = JSON.parse(read(work, 'package-lock.json', manifest.inputs['core/package-lock.json']))
  for (const [slot, entry] of Object.entries(lock.packages)) {
    if (!slot || entry.optional) continue
    requireMatch(JSON.parse(read(work, slot + '/package.json')).version === entry.version, slot)
  }
  return modules
}

function prepare(work, apps) {
  const modules = dependencies(work)
  mkdirSync(apps, { recursive: true })
  for (const [name, sha] of Object.entries(manifest.inputs)) {
    const vendor = manifest.ocr[name]
    write(apps, name, vendor ? read(modules, vendor, sha) : read(source, name, sha))
  }
  // Resolve the exact font CSS locally in each project. Everything else uses
  // the single installation in the isolated work directory.
  for (const app of projects) {
    for (const [file, sha] of Object.entries(manifest.fonts)) {
      const key = '@fontsource-variable/' + file
      write(apps, app + '/node_modules/' + key, read(modules, key, sha))
    }
  }
  console.log('Prepared source and OCR files:', Object.keys(manifest.inputs).length)
}

function build(work, apps) {
  const modules = dependencies(work)
  for (const [name, sha] of Object.entries(manifest.inputs)) read(apps, name, sha)
  for (const app of projects) {
    for (const [tool, arg] of [['typescript/bin/tsc', '-b'], ['vite/bin/vite.js', 'build']]) {
      const run = spawnSync(process.execPath, [join(modules, tool), arg], {
        cwd: join(apps, app), stdio: 'inherit', windowsHide: true
      })
      if (run.error) throw run.error
      requireMatch(run.status === 0, app + ' ' + tool)
    }
  }
}

function verify(work, apps) {
  const merged = new Map()
  for (const app of projects) {
    const dir = join(apps, app, 'dist')
    const expected = manifest.dist[app]
    sameNames(paths(dir), expected)
    for (const [file, [sha, size]] of Object.entries(expected)) {
      const data = read(dir, file, sha)
      requireMatch(data.length === size, file)
      const key = file === 'index.html' ? app + '.html' : file.endsWith('.gz') ? file + '.bin' : file
      if (merged.has(key)) requireMatch(merged.get(key).equals(data), 'collision ' + key)
      merged.set(key, data)
    }
  }
  sameNames([...merged.keys()], manifest.assets)
  for (const [file, [sha, size]] of Object.entries(manifest.assets)) {
    const data = merged.get(file)
    requireMatch(data.length === size && digest(data) === sha, 'asset ' + file)
  }
  const output = join(work, 'plate-projects')
  mkdirSync(output)
  for (const [file, data] of merged) write(output, file, data)
  console.log('Verified web assets:', merged.size)
}

function main() {
  sourceFiles()
  if (mode === 'sources' && !destination) return
  requireMatch(['init', 'stage', 'build', 'verify'].includes(mode) && destination,
    'expected sources or init|stage|build|verify WORK')
  const work = resolve(destination)
  const delta = relative(source, work)
  requireMatch(delta === '..' || delta.startsWith('..' + sep) || isAbsolute(delta),
    'choose a separate work directory')
  requireMatch(realpathSync(dirname(work)) === dirname(work), 'work parent')
  if (mode === 'init') {
    mkdirSync(work)
    for (const name of ['package.json', 'package-lock.json']) {
      const key = 'core/' + name
      write(work, name, read(source, key, manifest.inputs[key]))
    }
    return
  }
  requireMatch(realpathSync(work) === work, 'work directory')
  read(work, 'package.json', manifest.inputs['core/package.json'])
  const apps = join(work, 'web', 'projects')
  if (mode === 'stage') prepare(work, apps)
  if (mode === 'build') build(work, apps)
  if (mode === 'verify') verify(work, apps)
}

main()
