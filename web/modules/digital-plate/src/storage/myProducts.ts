import { normalizeQuery } from '@/data/localize'
import { newId } from '@/lib/nutrition'
import type { MealItem, MyProduct, Nutrition } from '@/types/nutrition'
import type { KV } from './kv'
import { myProductSchema, myProductsFileSchema } from './schema'

const MY_PRODUCTS_KEY = 'tarelka-my-products'
export const MAX_MY_PRODUCTS = 500

export const normalizeMyProducts = (value: unknown): MyProduct[] => {
  const top = myProductsFileSchema.safeParse(value)
  const list = top.success ? top.data.products : Array.isArray(value) ? value : []
  const result: MyProduct[] = []
  const seen = new Set<string>()
  for (const entry of list) {
    const parsed = myProductSchema.safeParse(entry)
    if (parsed.success && !seen.has(parsed.data.id)) { seen.add(parsed.data.id); result.push(parsed.data) }
  }
  return result.slice(0, MAX_MY_PRODUCTS)
}

export const loadMyProducts = (kv: KV): MyProduct[] => {
  const raw = kv.getItem(MY_PRODUCTS_KEY)
  if (!raw) return []
  try { return normalizeMyProducts(JSON.parse(raw)) } catch { return [] }
}

export const saveMyProducts = (kv: KV, products: MyProduct[]): boolean => {
  try { kv.setItem(MY_PRODUCTS_KEY, JSON.stringify({ version: 1, products: products.slice(0, MAX_MY_PRODUCTS) })); return true } catch { return false }
}

const sameName = (a: string, b: string) => normalizeQuery(a) === normalizeQuery(b)

/** Adds or updates (same barcode, or same name without barcode). Most recent first. */
export const upsertMyProduct = (products: MyProduct[], input: { label: string; nutrition: Nutrition; portion: number; pieceGrams?: number; barcode?: string }, now = new Date()): { products: MyProduct[]; product: MyProduct } => {
  const existing = products.find((product) => (input.barcode ? product.barcode === input.barcode : !product.barcode && sameName(product.label, input.label)))
  const product: MyProduct = {
    id: existing?.id ?? newId('mine'),
    label: input.label.trim().slice(0, 120),
    nutrition: input.nutrition,
    portion: Math.max(1, Math.min(3000, Math.round(input.portion))),
    pieceGrams: input.pieceGrams && input.pieceGrams >= 1 ? Math.min(3000, Math.round(input.pieceGrams)) : undefined,
    barcode: input.barcode,
    createdAt: existing?.createdAt ?? now.toISOString(),
    usedAt: now.toISOString(),
  }
  return { products: [product, ...products.filter((entry) => entry.id !== product.id)].slice(0, MAX_MY_PRODUCTS), product }
}

export const touchMyProduct = (products: MyProduct[], id: string, now = new Date()) => {
  const found = products.find((product) => product.id === id)
  return found ? [{ ...found, usedAt: now.toISOString() }, ...products.filter((product) => product.id !== id)] : products
}

export const removeMyProduct = (products: MyProduct[], id: string) => products.filter((product) => product.id !== id)

export const itemFromMyProduct = (product: MyProduct, grams = product.portion): MealItem => ({
  id: newId('mine'),
  label: product.label,
  myProductId: product.id,
  barcode: product.barcode,
  pieceGrams: product.pieceGrams,
  grams: Math.max(1, Math.min(3000, Math.round(grams))),
  nutrition: product.nutrition,
  source: product.barcode ? 'barcode' : 'mine',
})
