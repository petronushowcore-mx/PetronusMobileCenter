import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { writeReports } from './write-reports.mjs'

async function scenario(t) {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), 'export '))
  t.after(() => fs.rm(root, { force: true, recursive: true }))
  const files = ['journal', 'a', 'b'].map((name) => path.join(root, name))
  for (const file of files) await fs.writeFile(file, 'previous')
  const [input, a, b] = files
  const verify = async () => {
    assert.deepEqual((await fs.readdir(root)).sort(), ['a', 'b', 'journal'])
    for (const f of files) assert.equal(await fs.readFile(f, 'utf8'), 'previous')
  }
  return { input, a, b, verify, save: () => writeReports([input], [[a, 'A'], [b, 'B']]) }
}

test('the first report is untouched on a partial second write', async (t) => {
  const { verify, save } = await scenario(t)
  const open = fs.open
  let writes = 0
  t.mock.method(fs, 'open', async (...args) => {
    const handle = await open(...args)
    if (args[1] === 'wx' && ++writes === 2) {
      handle.writeFile = async () => {
        await handle.write('partial')
        throw Object.assign(new Error('disk full'), { code: 'ENOSPC' })
      }
    }
    return handle
  })
  await assert.rejects(save, { code: 'ENOSPC' })
  assert.equal(writes, 2)
  await verify()
})

test('failed rename removes only our own temporary files', async (t) => {
  const { verify, save } = await scenario(t)
  t.mock.method(fs, 'rename', async () => { throw new Error('rename failed') })
  await assert.rejects(save, /rename failed/)
  await verify()
})

test('refuse aliases and a database in the second destination', async (t) => {
  const { a, b, input, save } = await scenario(t)
  await fs.unlink(b)
  await fs.link(input, b)
  await assert.rejects(save, /matches/)
  await fs.unlink(b)
  await fs.link(a, b)
  await assert.rejects(save, /matches/)
  await fs.unlink(b)
  await fs.writeFile(b, 'SQLite format 3\0test')
  await assert.rejects(save, /SQLite/)
  assert.equal(await fs.readFile(b, 'utf8'), 'SQLite format 3\0test')
  assert.equal(await fs.readFile(a, 'utf8'), 'previous')
  assert.equal(await fs.readFile(input, 'utf8'), 'previous')
})

test('reserved paths and a normal repeat', async (t) => {
  const { input, a, b, save } = await scenario(t)
  for (const suffix of ['-waL', '-Shm', '-journal', '.lock']) {
    await assert.rejects(writeReports([input], [[path.join(input + suffix, 'test'), 'bad']]), /Reserved/)
    await assert.rejects(fs.stat(input + suffix), { code: 'ENOENT' })
  }
  await save()
  await save()
  assert.equal(await fs.readFile(a, 'utf8'), 'A')
  assert.equal(await fs.readFile(b, 'utf8'), 'B')
})
