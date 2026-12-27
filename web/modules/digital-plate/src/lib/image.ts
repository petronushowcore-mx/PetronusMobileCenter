export class ImageError extends Error {
  readonly code: 'read' | 'format' | 'canvas'
  constructor(code: 'read' | 'format' | 'canvas') { super(code); this.code = code; this.name = 'ImageError' }
}

const loadImage = (src: string) => new Promise<HTMLImageElement>((resolve, reject) => {
  const image = new Image()
  image.onload = () => resolve(image)
  image.onerror = () => reject(new ImageError('format'))
  image.src = src
})

const readFile = (file: Blob) => new Promise<string>((resolve, reject) => {
  const reader = new FileReader()
  reader.onerror = () => reject(new ImageError('read'))
  reader.onload = () => resolve(String(reader.result))
  reader.readAsDataURL(file)
})

const draw = (image: HTMLImageElement, maxSize: number, quality: number, square = false) => {
  const canvas = document.createElement('canvas')
  const context = canvas.getContext('2d')
  if (!context) throw new ImageError('canvas')
  if (square) {
    const side = Math.min(image.width, image.height)
    const size = Math.min(maxSize, side)
    canvas.width = size
    canvas.height = size
    context.drawImage(image, (image.width - side) / 2, (image.height - side) / 2, side, side, 0, 0, size, size)
  } else {
    const scale = Math.min(1, maxSize / Math.max(image.width, image.height))
    canvas.width = Math.max(1, Math.round(image.width * scale))
    canvas.height = Math.max(1, Math.round(image.height * scale))
    context.drawImage(image, 0, 0, canvas.width, canvas.height)
  }
  return canvas.toDataURL('image/jpeg', quality)
}

export const PHOTO_MAX = 1280
/** Diary thumbnail: 96 px square, JPEG q0.6 (about 2-4 KB). */
export const THUMB_SIZE = 96
export const THUMB_QUALITY = 0.6

/** Photo for the device store and the provider (max 1280 px) plus a small square thumbnail for the diary. */
export const preparePhoto = async (file: Blob): Promise<{ photo: string; thumb: string }> => {
  const source = await readFile(file)
  const image = await loadImage(source)
  return { photo: draw(image, PHOTO_MAX, 0.85), thumb: draw(image, THUMB_SIZE, THUMB_QUALITY, true) }
}

export const thumbFromDataUrl = async (dataUrl: string): Promise<string> => draw(await loadImage(dataUrl), THUMB_SIZE, THUMB_QUALITY, true)
