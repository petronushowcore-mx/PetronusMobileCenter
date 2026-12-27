import { z } from 'zod'
import { unmatchedFoodsSchema } from '@/recognition/schema'
import { isDishCode, isProductCode } from '@/data/foods'
import { MEAL_TYPES, UNITS } from '@/types/nutrition'

const num = z.number().finite()
export const nutritionSchema = z.object({
  calories: num.min(0).max(1000),
  protein: num.min(0).max(100),
  fat: num.min(0).max(100),
  carbs: num.min(0).max(100),
  fiber: num.min(0).max(100),
  sugar: num.min(0).max(100),
  saturatedFat: num.min(0).max(100),
  salt: num.min(0).max(100),
})

const shortText = z.string().max(200)
const dateKey = z.string().regex(/^\d{4}-\d{2}-\d{2}$/)

/** Codes from storage or an import file are whitelisted: unknown ones are dropped (items) or become 'provider' (meal). */
const knownProduct = z.string().max(64).optional().transform((id) => (isProductCode(id) ? id : undefined))
const knownItemDish = z.string().max(64).optional().transform((code) => (isDishCode(code) ? code : undefined))
const knownMealDish = z.string().min(1).max(64).transform((code) => (code === 'provider' || isDishCode(code) ? code : 'provider'))

export const mealItemSchema = z.object({
  id: z.string().min(1).max(120),
  productId: knownProduct,
  dishCode: knownItemDish,
  label: shortText.optional(),
  grams: num.min(0).max(5000),
  nutrition: nutritionSchema,
  source: z.enum(['recipe', 'manual', 'custom', 'provider', 'barcode', 'mine']),
  edited: z.boolean().optional(),
  unit: z.enum(UNITS).optional(),
  count: num.min(0.5).max(50).optional(),
  myProductId: z.string().max(120).optional(),
  pieceGrams: num.min(1).max(3000).optional(),
  barcode: z.string().regex(/^[0-9A-Za-z-]{4,32}$/).optional(),
})

export const mealSchema = z.object({
  id: z.string().min(1).max(120),
  date: dateKey,
  consumedAt: z.iso.datetime({ offset: true }).max(40).optional(),
  consumedUtcOffsetMinutes: z.number().int().min(-840).max(840).optional(),
  ownerConfirmedAt: z.iso.datetime({ offset: true }).max(40).optional(),
  createdAt: z.string().max(40),
  updatedAt: z.string().max(40).optional(),
  type: z.enum(MEAL_TYPES),
  dishCode: knownMealDish,
  dishLabel: shortText.optional(),
  unmatchedFoods: unmatchedFoodsSchema,
  items: z.array(mealItemSchema).max(60),
  thumb: z.string().startsWith('data:image/').max(200_000).optional(),
  photoId: z.string().max(120).optional(),
  confidence: num.min(0).max(1).optional(),
  status: z.enum(['done', 'pending', 'review', 'failed']),
  provider: z.string().max(80).optional(),
  attempts: z.number().int().min(0).max(1000).optional(),
  lastError: z.string().max(300).optional(),
  nextAttemptAt: z.string().max(40).optional(),
  nutritionSource: z.enum(['reference', 'provider', 'mixed']).optional(),
  photoPurgedAt: z.string().max(40).optional(),
})

export const goalsSchema = z.object({
  calories: num.min(800).max(10000),
  proteinPercent: num.min(0).max(100),
  fatPercent: num.min(0).max(100),
  carbsPercent: num.min(0).max(100),
}).refine((goals) => Math.round(goals.proteinPercent + goals.fatPercent + goals.carbsPercent) === 100, { message: 'percent sum must be 100' })


/** Every field is checked separately: one broken value falls back to its default, the rest is kept. */
export const settingsFieldSchemas = {
  locale: z.enum(['en']),
  photoRetentionDays: z.union([z.literal(7), z.literal(30), z.literal(90), z.literal(365), z.null()]),
  vegGoal: num.min(0).max(2000),
  fiberGoal: num.min(0).max(100),
  saltMax: num.min(0.5).max(20),
  sugarMax: num.min(0).max(300),
  waterGoal: num.min(0).max(6000),
  waterCupMl: z.number().int().min(50).max(2000).optional(),
  vegCountProduce: z.boolean(),
} as const

export const myProductSchema = z.object({
  id: z.string().min(1).max(120),
  label: z.string().min(1).max(120),
  nutrition: nutritionSchema,
  portion: num.min(1).max(3000),
  pieceGrams: num.min(1).max(3000).optional(),
  barcode: z.string().regex(/^[0-9A-Za-z-]{4,32}$/).optional(),
  createdAt: z.string().max(40),
  usedAt: z.string().max(40).optional(),
})

export const myProductsFileSchema = z.object({ version: z.literal(1), products: z.array(z.unknown()) })

export const bodyLogSchema = z.object({
  version: z.literal(1),
  water: z.record(z.string(), z.unknown()),
  weight: z.record(z.string(), z.unknown()),
})
export const waterValueSchema = z.number().int().min(0).max(10000)
export const weightValueSchema = num.min(20).max(400)
export const dateKeySchema = dateKey

/** Legacy (v1) record written by the original app. Only what migration needs is required. */
export const legacyMealSchema = z.object({
  id: z.string().min(1),
  date: dateKey,
  createdAt: z.string(),
  type: z.string(),
  name: z.string().optional(),
  items: z.array(z.object({
    id: z.string(),
    productId: z.string().optional(),
    name: z.string().optional(),
    grams: num.min(0).max(5000),
    nutrition: nutritionSchema.partial().extend({ calories: num.min(0).max(1000), protein: num.min(0).max(100), fat: num.min(0).max(100), carbs: num.min(0).max(100) }),
    source: z.string().optional(),
  })),
  image: z.string().optional(),
  confidence: num.min(0).max(1).optional(),
})

export const exportSchema = z.object({
  app: z.literal('tarelka'),
  version: z.union([z.literal(2), z.literal(3), z.literal(4), z.literal(5)]),
  exportedAt: z.string(),
  meals: z.array(z.unknown()),
  goals: z.unknown().optional(),
  settings: z.unknown().optional(),
  body: z.unknown().optional(),
  eatingJournal: z.unknown().optional(),
  myProducts: z.array(z.unknown()).optional(),
  includesPhotos: z.boolean().optional(),
})

/** Full photo attached to an exported meal (only when the user ticked "include full photos"). */
export const exportedPhotoSchema = z.string().regex(/^data:image\/(jpeg|png|webp);base64,[A-Za-z0-9+/=]+$/).max(8_000_000)
