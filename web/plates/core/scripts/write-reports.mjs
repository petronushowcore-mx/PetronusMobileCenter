// Independent CLI helper. Prepare every report before publishing the first.
// Each rename commits one file. There is no transaction across two renames.
import fs from 'node:fs/promises'
import path from 'node:path'
import { randomUUID } from 'node:crypto'
import { Buffer } from 'node:buffer'

const reserved = /(?:-wal|-shm|-journal|\.lock)[. ]*$/i
const identity = (stat) => String(stat.dev) + ':' + String(stat.ino)
const sqlite = Buffer.from('SQLite format 3\0')
async function inspect(file, occupied, conflict) {
  for (let p = file; p !== path.dirname(p); p = path.dirname(p)) {
    if (reserved.test(path.basename(p))) throw new Error('Reserved file name. Choose another path.')
  }
  for (const suffix of ['-wal', '-shm', '-journal']) {
    if (await entry(file + suffix)) throw new Error('This file has SQLite journals. Choose another path.')
  }
  const stat = await entry(file)
  if (!stat) return null
  if (occupied.has(identity(await fs.stat(file, { bigint: true })))) throw new Error(conflict)
  if (!stat.isFile()) throw new Error('A report requires a regular file.')
  const handle = await fs.open(file, 'r')
  try {
    const header = Buffer.alloc(sqlite.length)
    await handle.read(header, 0, header.length, 0)
    if (header.equals(sqlite)) throw new Error('The output file cannot replace the SQLite database.')
    return identity(await handle.stat({ bigint: true }))
  } finally {
    await handle.close()
  }
}

async function entry(file) {
  try {
    return await fs.lstat(file, { bigint: true })
  } catch (error) {
    if (error.code === 'ENOENT') return null
    throw error
  }
}

export async function writeReports(inputs, outputs, conflict = 'The report file matches the input journal or another report') {
  const sources = new Set()
  for (const input of inputs) sources.add(identity(await fs.stat(input, { bigint: true })))
  const occupied = new Set(sources)
  const names = new Set()
  const pending = []
  for (const [result, text] of outputs) {
    const file = path.resolve(result)
    const name = path.sep === '\\' ? file.toLowerCase() : file
    if (names.has(name)) throw new Error(conflict)
    names.add(name)
    const original = await inspect(file, occupied, conflict)
    if (original !== null) occupied.add(original)
    pending.push({ file, text, original })
  }
  const created = new Set()
  try {
    for (const item of pending) {
      const dir = path.dirname(item.file)
      await fs.mkdir(dir, { recursive: true })
      const tmp = path.join(dir, '.export-' + randomUUID() + '.tmp')
      const handle = await fs.open(tmp, 'wx', 0o600)
      created.add(tmp)
      item.tmp = tmp
      try {
        await handle.writeFile(item.text, 'utf8')
        await handle.sync()
      } finally {
        await handle.close()
      }
    }
    for (const { file, original } of pending) {
      if (await inspect(file, sources, conflict) !== original) throw new Error('The report file changed. Export again.')
    }
    for (const { file, tmp } of pending) {
      await fs.rename(tmp, file)
      created.delete(tmp)
    }
  } finally {
    await Promise.all([...created].map((tmp) => fs.unlink(tmp)))
  }
}
