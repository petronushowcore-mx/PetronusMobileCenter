import { getDish, getProduct } from '@/data/foods'
import { own } from '@/lib/table'
import { CATEGORY_NAMES, DISH_NAME_EN_OVERRIDES, PRODUCT_NAMES_EN, PRODUCT_TAGS } from '@/data/names-en'
import type { Locale, MealItem, ProductCategory } from '@/types/nutrition'

const titleCase = (code: string) => code.replace(/_/g, ' ').replace(/^\w/, (c) => c.toUpperCase())

export const dishName = (code: string, _locale: Locale): string => {
  return own(DISH_NAME_EN_OVERRIDES, code) ?? titleCase(code)
}

export const productName = (id: string, _locale: Locale): string => {
  const product = getProduct(id)
  if (!product) return id
  return own(PRODUCT_NAMES_EN, id) ?? titleCase(id)
}

export const categoryName = (category: ProductCategory, locale: Locale) => own(CATEGORY_NAMES, category)?.[locale] ?? category

export const itemName = (item: MealItem, locale: Locale): string => {
  if (item.productId && getProduct(item.productId)) return productName(item.productId, locale)
  if (item.dishCode && getDish(item.dishCode)) return dishName(item.dishCode, locale)
  return item.label ?? '?'
}

export const productSearchText = (id: string) => {
  const product = getProduct(id)
  return [product?.name, own(PRODUCT_NAMES_EN, id), id, own(PRODUCT_TAGS, id), product && CATEGORY_NAMES[product.category].en]
    .filter(Boolean).join(' ')
}

export const dishSearchText = (code: string) => [getDish(code)?.name, dishName(code, 'en'), code].filter(Boolean).join(' ')

/** Use lowercase and collapse whitespace in all searches. */
export const normalizeQuery = (value: string) => value.toLowerCase().replace(/\s+/g, ' ').trim()

export const matches = (haystack: string, query: string) => {
  const q = normalizeQuery(query)
  if (!q) return true
  const h = normalizeQuery(haystack)
  return q.split(' ').every((word) => h.includes(word))
}
