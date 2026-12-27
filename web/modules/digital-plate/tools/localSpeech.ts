import { spawn } from 'node:child_process'
import { mkdtemp, readFile, rm, rmdir, stat, writeFile } from 'node:fs/promises'
import type { IncomingMessage, ServerResponse } from 'node:http'
import { tmpdir } from 'node:os'
import { isAbsolute, join } from 'node:path'
import type { Plugin } from 'vite'

const route = '/__tarelka/transcribe'
const sampleRate = 16_000
const maxAudioBytes = 44 + 30 * sampleRate * 2
const maxTranscriptBytes = 16_384
const loopbackAddresses = new Set(['127.0.0.1', '::1', '::ffff:127.0.0.1'])
const loopbackHost = /^(?:127\.0\.0\.1|localhost|\[::1\])(?::[0-9]{1,5})?$/

class SpeechError extends Error {
  readonly status: number
  readonly code: string

  constructor(status: number, code: string) {
    super(code)
    this.status = status
    this.code = code
  }
}

function header(request: IncomingMessage, name: string) {
  const entries = request.headersDistinct[name]
  return entries?.length === 1 ? entries[0] : undefined
}

function send(response: ServerResponse, status: number, payload: { text: string } | { error: string }) {
  if (response.destroyed || response.writableEnded) return
  response.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'Connection': 'close',
  })
  response.end(JSON.stringify(payload))
}

function readAudio(request: IncomingMessage, signal: AbortSignal) {
  return new Promise<Buffer>((resolve, reject) => {
    const chunks: Buffer[] = []
    let length = 0

    function cleanup() {
      signal.removeEventListener('abort', onAbort)
      request.off('data', onData)
      request.off('end', onEnd)
      request.off('error', onError)
    }

    function fail(error: unknown) {
      cleanup()
      request.pause()
      reject(error)
    }

    function onAbort() { fail(signal.reason) }
    function onError() { fail(new SpeechError(400, 'bad_audio')) }
    function onEnd() {
      cleanup()
      resolve(Buffer.concat(chunks, length))
    }
    function onData(chunk: Buffer) {
      length += chunk.length
      if (length > maxAudioBytes) return fail(new SpeechError(413, 'recording_too_large'))
      chunks.push(chunk)
    }

    if (signal.aborted) return onAbort()
    signal.addEventListener('abort', onAbort, { once: true })
    request.on('data', onData)
    request.once('end', onEnd)
    request.once('error', onError)
  })
}

function checkAudio(wav: Buffer) {
  if (wav.length < 46 || wav.length % 2 !== 0 || wav.toString('latin1', 0, 4) !== 'RIFF' ||
      wav.readUInt32LE(4) !== wav.length - 8 || wav.toString('latin1', 8, 16) !== 'WAVEfmt ' ||
      wav.readUInt32LE(16) !== 16 || wav.readUInt16LE(20) !== 1 || wav.readUInt16LE(22) !== 1 ||
      wav.readUInt32LE(24) !== sampleRate || wav.readUInt32LE(28) !== sampleRate * 2 ||
      wav.readUInt16LE(32) !== 2 || wav.readUInt16LE(34) !== 16 ||
      wav.toString('latin1', 36, 40) !== 'data' || wav.readUInt32LE(40) !== wav.length - 44) {
    throw new SpeechError(400, 'bad_audio')
  }
}

function runWhisper(executable: string, args: string[], signal: AbortSignal) {
  signal.throwIfAborted()
  return new Promise<void>((resolve, reject) => {
    const child = spawn(executable, args, {
      signal,
      killSignal: 'SIGKILL',
      shell: false,
      windowsHide: true,
      stdio: 'ignore',
    })
    let processError: Error | undefined
    child.once('error', error => { processError = error })
    child.once('close', code => {
      if (signal.aborted) reject(signal.reason)
      else if (processError || code !== 0) reject(new SpeechError(502, 'speech_failed'))
      else resolve()
    })
  })
}

async function transcribe(wav: Buffer, locale: string, executable: string, model: string, signal: AbortSignal) {
  const directory = await mkdtemp(join(tmpdir(), 'tarelka-speech-'))
  const recording = join(directory, 'speech.wav')
  const output = join(directory, 'transcript')
  const transcript = `${output}.txt`
  try {
    signal.throwIfAborted()
    await writeFile(recording, wav, { flag: 'wx', mode: 0o600 })
    await runWhisper(executable, [
      '-m', model, '-f', recording, '-l', locale, '-t', '2', '-nt', '-otxt', '-of', output,
    ], signal)
    signal.throwIfAborted()
    if ((await stat(transcript)).size > maxTranscriptBytes) throw new SpeechError(502, 'speech_failed')
    const text = (await readFile(transcript, 'utf8')).trim()
    if (!text) throw new SpeechError(422, 'speech_empty')
    return text
  } finally {
    await Promise.all([rm(recording, { force: true }), rm(transcript, { force: true })])
    await rmdir(directory)
  }
}

export function createLocalSpeechPlugin(): Plugin {
  const executable = process.env.TARELKA_ASR_EXECUTABLE ?? ''
  const model = process.env.TARELKA_ASR_MODEL ?? ''
  const enabled = [executable, model].every(path => isAbsolute(path) && !/^[\\/]{2}/.test(path))
  let busy = false

  async function handle(request: IncomingMessage, response: ServerResponse) {
    if (request.method !== 'POST') {
      response.setHeader('Allow', 'POST')
      return send(response, 405, { error: 'method_not_allowed' })
    }
    const host = header(request, 'host')
    if (!host || !loopbackHost.test(host) || !loopbackAddresses.has(request.socket.remoteAddress ?? '') ||
        header(request, 'origin') !== `http://${host}`) return send(response, 403, { error: 'wrong_origin' })
    if (!enabled) return send(response, 503, { error: 'speech_disabled' })
    const locale = header(request, 'x-tarelka-locale')
    if (locale !== 'en') return send(response, 400, { error: 'bad_locale' })
    if (header(request, 'content-type') !== 'audio/wav') return send(response, 415, { error: 'bad_audio' })
    const length = header(request, 'content-length')
    if (length !== undefined && Number(length) > maxAudioBytes) return send(response, 413, { error: 'recording_too_large' })
    if (busy) return send(response, 409, { error: 'speech_busy' })

    busy = true
    const disconnected = new AbortController()
    const onClose = () => disconnected.abort()
    response.once('close', onClose)
    const deadline = AbortSignal.timeout(60_000)
    const signal = AbortSignal.any([disconnected.signal, deadline])
    try {
      const wav = await readAudio(request, signal)
      checkAudio(wav)
      const text = await transcribe(wav, locale, executable, model, signal)
      send(response, 200, { text })
    } catch (error) {
      if (disconnected.signal.aborted) return
      if (deadline.aborted) return send(response, 504, { error: 'speech_timeout' })
      if (error instanceof SpeechError) return send(response, error.status, { error: error.code })
      send(response, 502, { error: 'speech_failed' })
    } finally {
      response.off('close', onClose)
      busy = false
    }
  }

  function middleware(request: IncomingMessage, response: ServerResponse, next: () => void) {
    if (request.url !== route) return next()
    void handle(request, response)
  }

  return {
    name: 'tarelka-local-speech',
    config: () => ({ define: { 'import.meta.env.VITE_TARELKA_LOCAL_SPEECH': JSON.stringify(enabled ? '1' : '0') } }),
    configureServer: server => { server.middlewares.use(middleware) },
    configurePreviewServer: server => { server.middlewares.use(middleware) },
  }
}
