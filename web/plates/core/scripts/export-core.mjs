import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { writeReports } from './write-reports.mjs'
import { fileURLToPath } from 'node:url'
import { createCoreJsonl } from '../src/lib/coreExport.js'

const [inputArg = 'examples/diary.json', outputArg = 'exports/core.jsonl'] = process.argv.slice(2)
const inputPath = resolve(process.cwd(), inputArg)
const outputPath = resolve(process.cwd(), outputArg)
const sameFileError = 'Choose a different export file. You cannot overwrite the original diary.'
if (inputPath === outputPath) throw new Error(sameFileError)
const input = JSON.parse(await readFile(inputPath, 'utf8'))

if (!Array.isArray(input.meals) || !input.goals || typeof input.goals !== 'object') {
  throw new Error('Expected JSON with meals (array) and goals (object).')
}

const example = fileURLToPath(new URL('../examples/diary.json', import.meta.url))
const synthetic = inputPath === example || input.synthetic === true
const jsonl = createCoreJsonl(input.meals, input.goals, { synthetic })
await writeReports([inputPath], [[outputPath, jsonl]], sameFileError)
console.log(`Exported ${jsonl ? jsonl.trim().split('\n').length : 0} entries to ${outputPath}`)
