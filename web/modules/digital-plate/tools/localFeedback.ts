import { randomUUID } from 'node:crypto'
import { link, lstat, mkdir, open, realpath, unlink } from 'node:fs/promises'
import type { IncomingMessage, ServerResponse } from 'node:http'
import { dirname, isAbsolute, join, relative, resolve } from 'node:path'
import type { Plugin } from 'vite'

const ROUTE = '/__tarelka/feedback'
const MAX_MESSAGE_LENGTH = 2000
const MAX_BODY_BYTES = 16 * 1024
const UUID = /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/
const HOST = /^(?:localhost|127\.0\.0\.1|\[::1\])(?::([1-9][0-9]{0,4}))?$/i
const LOOPBACK = new Set(['127.0.0.1', '::1', '::ffff:127.0.0.1'])

type Feedback = { id: string; message: string }

function hasCode(error: unknown, code: string): boolean {
  return error instanceof Error && 'code' in error && error.code === code
}

function fromLocalPage(request: IncomingMessage): boolean {
  const host = request.headers.host
  const address = request.socket.remoteAddress
  const match = host?.match(HOST)
  if (!address || !LOOPBACK.has(address) || !match || Number(match[1]) > 65535) return false
  const scheme = 'encrypted' in request.socket && request.socket.encrypted ? 'https' : 'http'
  return request.headers.origin === scheme + '://' + host
}

function send(response: ServerResponse, status: number, body: object, close = false): void {
  response.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    ...(close && { Connection: 'close' }),
  })
  response.end(JSON.stringify(body))
}

function parseFeedback(bytes: Buffer): Feedback | null {
  try {
    const decoded = new TextDecoder('utf-8', { fatal: true }).decode(bytes)
    const body: unknown = JSON.parse(decoded)
    if (!body || typeof body !== 'object' || Object.keys(body).length !== 2) return null
    if (!('id' in body) || typeof body.id !== 'string' || body.id.length !== 36 || !UUID.test(body.id)) return null
    if (!('message' in body) || typeof body.message !== 'string' ||
        !body.message.trim() || body.message.length > MAX_MESSAGE_LENGTH) return null
    return { id: body.id, message: body.message }
  } catch {
    return null
  }
}

// Check the existing parent before a mkdir, and refuse symlinks or junctions on sight.
async function ensureCanonicalDirectory(directory: string): Promise<void> {
  let canonical: string
  try {
    canonical = await realpath(directory)
  } catch (error) {
    const parent = dirname(directory)
    if (!hasCode(error, 'ENOENT') || parent === directory) throw error
    await ensureCanonicalDirectory(parent)
    try {
      await mkdir(directory, { mode: 0o700 })
    } catch (mkdirError) {
      if (!hasCode(mkdirError, 'EEXIST')) throw mkdirError
    }
    canonical = await realpath(directory)
  }
  if (relative(directory, canonical) || !(await lstat(directory)).isDirectory()) {
    throw new Error('The feedback inbox is not a canonical directory')
  }
}

async function verifyExisting(target: string, feedback: Feedback): Promise<'same' | 'conflict' | 'missing'> {
  let info
  try {
    info = await lstat(target)
  } catch (error) {
    if (hasCode(error, 'ENOENT')) return 'missing'
    throw error
  }
  if (!info.isFile() || info.size > MAX_BODY_BYTES + 256) return 'conflict'
  const input = await open(target, 'r')
  try {
    const bytes = Buffer.alloc(MAX_BODY_BYTES + 257)
    const { bytesRead } = await input.read(bytes, 0, bytes.length, 0)
    if (bytesRead !== info.size) return 'conflict'
    const record = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes.subarray(0, bytesRead)))
    return record && Object.keys(record).length === 3 &&
      record.id === feedback.id && record.message === feedback.message &&
      typeof record.createdAt === 'string' && Number.isFinite(Date.parse(record.createdAt)) ? 'same' : 'conflict'
  } catch (error) {
    if (error instanceof SyntaxError || error instanceof TypeError) return 'conflict'
    throw error
  } finally {
    await input.close()
  }
}

async function persist(directory: string, feedback: Feedback): Promise<'same' | 'conflict'> {
  await ensureCanonicalDirectory(directory)
  const target = join(directory, feedback.id + '.json')
  const existing = await verifyExisting(target, feedback)
  if (existing !== 'missing') return existing

  const temporary = join(directory, '.' + feedback.id + '-' + randomUUID() + '.tmp')
  const output = await open(temporary, 'wx', 0o600)
  try {
    try {
      await output.writeFile(JSON.stringify({ ...feedback, createdAt: new Date().toISOString() }) + '\n')
      await output.sync()
    } finally {
      await output.close()
    }
    // Publish a fully written file without ever replacing an existing receipt.
    try {
      await link(temporary, target)
    } catch (error) {
      if (!hasCode(error, 'EEXIST')) throw error
    }
    if (process.platform !== 'win32') {
      const handle = await open(directory, 'r')
      try {
        await handle.sync()
      } finally {
        await handle.close()
      }
    }
    const result = await verifyExisting(target, feedback)
    if (result === 'missing') throw new Error('Feedback record disappeared before confirmation')
    return result
  } finally {
    await unlink(temporary)
  }
}

async function receive(request: IncomingMessage, response: ServerResponse, directory: string): Promise<void> {
  if (request.method !== 'POST') {
    response.setHeader('Allow', 'POST')
    send(response, 405, { error: 'method_not_allowed' })
    return
  }
  if (!fromLocalPage(request)) {
    send(response, 403, { error: 'origin_rejected' }, true)
    return
  }
  if (!/^application\/json(?:\s*;\s*charset=utf-8)?$/i.test(request.headers['content-type'] ?? '')) {
    send(response, 415, { error: 'content_type_rejected' }, true)
    return
  }
  if (Number(request.headers['content-length']) > MAX_BODY_BYTES) {
    send(response, 413, { error: 'body_too_large' }, true)
    return
  }
  let received = 0
  const chunks: Buffer[] = []
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    received += chunk.length
    if (received > MAX_BODY_BYTES) {
      send(response, 413, { error: 'body_too_large' }, true)
      return
    }
    chunks.push(chunk)
  }
  const feedback = parseFeedback(Buffer.concat(chunks, received))
  if (!feedback) {
    send(response, 400, { error: 'invalid_feedback' })
    return
  }
  if (await persist(directory, feedback) === 'conflict') {
    send(response, 409, { error: 'feedback_id_conflict' })
    return
  }
  send(response, 200, { id: feedback.id, status: 'sent' })
}

export function createLocalFeedbackPlugin(inboxPath = process.env.TARELKA_FEEDBACK_INBOX): Plugin {
  if (inboxPath && (!isAbsolute(inboxPath) ||
      (process.platform === 'win32' && !/^[a-z]:[\\/]/i.test(inboxPath)))) {
    throw new Error('TARELKA_FEEDBACK_INBOX must be an absolute local directory')
  }
  const directory = inboxPath ? resolve(inboxPath) : undefined
  const middleware = (request: IncomingMessage, response: ServerResponse, next: () => void) => {
    if (!directory || request.url !== ROUTE) {
      next()
      return
    }
    void receive(request, response, directory).catch(() => {
      if (!response.headersSent && !response.destroyed) send(response, 503, { error: 'feedback_inbox_unavailable' }, true)
    })
  }
  return {
    name: 'tarelka-local-feedback',
    config: () => ({
      define: { 'import.meta.env.VITE_TARELKA_LOCAL_FEEDBACK': JSON.stringify(directory ? '1' : '0') },
    }),
    configureServer(server) {
      server.middlewares.use(middleware)
    },
    configurePreviewServer(server) {
      server.middlewares.use(middleware)
    },
  }
}
