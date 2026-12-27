import { spawnSync } from 'node:child_process'
import { linkSync, mkdtempSync, readFileSync, rmSync, rmdirSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { expect, it } from 'vitest'

const script = resolve('scripts/export-core.mjs')
const diary = readFileSync(resolve('examples/diary.json'))

it('protects the source diary through path aliases and hard links, but allows separate re-exports', () => {
  const cwd = mkdtempSync(join(tmpdir(), 'tarelka export-'))
  const input = join(cwd, 'diary.json')
  const alias = join(cwd, 'alias.jsonl')
  const output = join(cwd, 'output.jsonl')
  const run = (path: string) => spawnSync(process.execPath, [script, 'diary.json', path], { cwd, encoding: 'utf8' })
  try {
    writeFileSync(input, diary)
    linkSync(input, alias)
    for (const path of ['./diary.json', alias]) {
      const result = run(path)
      expect(result.status).toBe(1)
      expect(result.stderr).toContain('You cannot overwrite the original diary')
      expect(readFileSync(input)).toEqual(diary)
    }

    expect(run(output).status).toBe(0)
    const first = readFileSync(output, 'utf8')
    expect(first.trim().split('\n')).toHaveLength(17)
    writeFileSync(output, first + 'previous tail')
    expect(run(output).status).toBe(0)
    expect(readFileSync(output, 'utf8')).toBe(first)
    expect(readFileSync(input)).toEqual(diary)
  } finally {
    for (const path of [output, alias, input]) rmSync(path, { force: true })
    rmdirSync(cwd)
  }
}, 30_000)
