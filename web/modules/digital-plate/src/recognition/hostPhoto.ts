import { ImageError } from '@/lib/image'
import { withDeadline } from './deadline'

export const MAX_HOST_PHOTO_BYTES = 8 * 1024 * 1024
const MAX_BASE64_LENGTH = 4 * Math.ceil(MAX_HOST_PHOTO_BYTES / 3)
const CAPTURE_TIMEOUT_MS = 120_000

export type HostPhotoResult = { mimeType: 'image/jpeg' | 'image/png' | 'image/webp'; base64: string }
export type HostPhotoRequest = (options: { signal: AbortSignal }) => Promise<HostPhotoResult | null>
export type PhotoCapture = (signal: AbortSignal) => Promise<Blob | null>

/** The result crosses a native/JavaScript boundary and has to be checked at runtime. */
export function parseHostPhoto(value: unknown): Blob | null {
  if (value === null) return null
  if (typeof value !== 'object' || !value || !('mimeType' in value) || !('base64' in value)) throw new ImageError('format')
  const { mimeType, base64 } = value
  if (mimeType !== 'image/jpeg' && mimeType !== 'image/png' && mimeType !== 'image/webp') throw new ImageError('format')
  if (typeof base64 !== 'string' || !base64.length || base64.length > MAX_BASE64_LENGTH ||
      base64.length % 4 !== 0 || /[^A-Za-z0-9+/=]/.test(base64)) throw new ImageError('format')
  let decoded: string
  try { decoded = atob(base64) } catch { throw new ImageError('format') }
  if (decoded.length > MAX_HOST_PHOTO_BYTES) throw new ImageError('format')
  const signatureMatches = mimeType === 'image/jpeg' ? decoded.startsWith('\xFF\xD8\xFF')
    : mimeType === 'image/png' ? decoded.startsWith('\x89PNG\r\n\x1A\n')
    : decoded.startsWith('RIFF') && decoded.startsWith('WEBP', 8)
  if (!signatureMatches) throw new ImageError('format')
  const bytes = new Uint8Array(decoded.length)
  for (let index = 0; index < decoded.length; index++) bytes[index] = decoded.charCodeAt(index)
  return new Blob([bytes], { type: mimeType })
}

export const createHostPhotoCapture = (request: HostPhotoRequest): PhotoCapture => async (signal) =>
  parseHostPhoto(await withDeadline((captureSignal) => request({ signal: captureSignal }), {
    signal,
    timeoutMs: CAPTURE_TIMEOUT_MS,
    onTimeout: () => new ImageError('read'),
  }))
