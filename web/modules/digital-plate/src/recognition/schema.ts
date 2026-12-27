import { z } from 'zod'
import { isDishCode, isProductCode } from '@/data/foods'
import { isPlausibleNutrition } from '@/lib/plausibility'
import { RecognizerResponseError, type RecognitionResult } from './types'

const finiteNonNeg = z.number().finite().min(0)

export const wireNutritionSchema = z.object({
  calories: finiteNonNeg.max(1000),
  protein: finiteNonNeg.max(100),
  fat: finiteNonNeg.max(100),
  carbs: finiteNonNeg.max(100),
  fiber: finiteNonNeg.max(100).optional(),
  sugar: finiteNonNeg.max(100).optional(),
  saturatedFat: finiteNonNeg.max(100).optional(),
  salt: finiteNonNeg.max(100).optional(),
})

const codeSchema = z.string().max(200)
/** Whitelist: a code is kept only when it is a known local dish/product; anything else ("__proto__", "constructor", typos) is dropped and the provider's name is used. */
const dishCodeSchema = codeSchema.optional().transform((code) => (isDishCode(code) && code !== 'manual_meal' ? code : undefined))
const productCodeSchema = codeSchema.optional().transform((code) => (isProductCode(code) ? code : undefined))
const nameSchema = z.string().trim().min(1).max(120)
export const unmatchedFoodsSchema = z.array(nameSchema).max(5).optional()

/** What a provider (or the MCC host bridge) must return. Everything coming from outside is validated here. */
export const wireResultSchema = z.object({
  dish: z.object({ name: nameSchema, code: dishCodeSchema }),
  confidence: z.number().finite().min(0).max(1),
  items: z.array(z.object({
    name: nameSchema,
    code: productCodeSchema,
    grams: z.number().finite().gt(0).max(5000),
    per100: wireNutritionSchema,
  })).min(1).max(30),
  alternatives: z.array(z.object({ name: nameSchema, code: dishCodeSchema, confidence: z.number().finite().min(0).max(1) })).max(5).optional(),
  model: z.string().max(120).optional(),
  usesReferencePortions: z.boolean().optional(),
  unmatchedFoods: unmatchedFoodsSchema,
})

export type WireResult = z.input<typeof wireResultSchema>
const noFoodSchema = z.object({ kind: z.enum(['not_food', 'unrecognized']) })

export const parseWireResult = (raw: unknown, provider: string): RecognitionResult => {
  const noFood = noFoodSchema.safeParse(raw)
  if (noFood.success) throw new RecognizerResponseError(noFood.data.kind)
  const parsed = wireResultSchema.safeParse(raw)
  if (!parsed.success) throw new RecognizerResponseError('invalid_response', `invalid provider response: ${parsed.error.issues.slice(0, 3).map((issue) => `${issue.path.join('.')} ${issue.code}`).join('; ')}`)
  const value = parsed.data
  return {
    dishName: value.dish.name,
    dishCode: value.dish.code,
    confidence: value.confidence,
    items: value.items.map((item) => ({
      name: item.name,
      code: item.code,
      grams: Math.round(item.grams),
      per100: { fiber: 0, sugar: 0, saturatedFat: 0, salt: 0, ...item.per100 },
    })),
    alternatives: value.alternatives ?? [],
    provider,
    model: value.model,
    usesReferencePortions: value.usesReferencePortions,
    unmatchedFoods: value.unmatchedFoods,
    implausible: value.items.some((item) => !isPlausibleNutrition(item.per100)),
  }
}
