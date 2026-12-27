export type Nutrition = {
  calories: number
  protein: number
  fat: number
  carbs: number
  fiber: number
  sugar: number
  saturatedFat: number
  salt: number
}

export type ProductCategory = 'protein' | 'bakery' | 'side' | 'breakfast' | 'snacks' | 'dairy' | 'produce' | 'sweets' | 'sauces'

export type Product = {
  id: string
  /** English reference name for data/localize.ts */
  name: string
  category: ProductCategory
  portion: number
  nutrition: Nutrition
  isVeg?: boolean
  /** Grams in one piece (egg, bun, apple...) - enables the "pcs" unit. */
  pieceGrams?: number
  /** Grams in one tablespoon - enables the "tbsp" unit. */
  spoonGrams?: number
}

export type RecipePart = {
  productId: string
  share: number
}

/** Where the per-100 g numbers of a dish come from. 'reference' = a reference table (ref names the table). */
export type NutritionRef = { kind: 'reference'; ref: string }

export type Dish = {
  id: string
  name: string
  portion: number
  nutrition: Nutrition
  recipe?: RecipePart[]
  /** Source of the nutrition numbers (reference table). Provider estimates are marked on items/meals, not here. */
  source: NutritionRef
}

export const MEAL_TYPES = ['breakfast', 'lunch', 'dinner', 'snack'] as const
export type MealType = (typeof MEAL_TYPES)[number]

export type ItemSource = 'recipe' | 'manual' | 'custom' | 'provider' | 'barcode' | 'mine'

export const UNITS = ['g', 'piece', 'spoon'] as const
export type Unit = (typeof UNITS)[number]

export type MealItem = {
  id: string
  /** Code of a product from the local base; the name is localized from it. */
  productId?: string
  /** Code of a whole dish from the local base (dish without recipe). */
  dishCode?: string
  /** Free-text label only for custom items and provider items without a local code. */
  label?: string
  grams: number
  /** Per 100 g. */
  nutrition: Nutrition
  source: ItemSource
  /** True once the user changed grams by hand: portion scaling never touches it. */
  edited?: boolean
  /** Display unit; grams stay the source of truth (grams = count * unit weight). */
  unit?: Unit
  count?: number
  /** Saved "my product" id or scanned barcode, when the item came from there. */
  myProductId?: string
  /** Grams in one piece, copied from "My products" when the product has it (enables the "pcs" unit). */
  pieceGrams?: number
  barcode?: string
}

/** reference - all numbers from reference tables or the user; provider - estimate of the cloud provider; mixed - both. */
export type NutritionSource = 'reference' | 'provider' | 'mixed'

/** done - counted; pending - waits for the provider; review - low confidence, needs the user; failed - provider could not count. */
export type MealStatus = 'done' | 'pending' | 'review' | 'failed'

export type Meal = {
  id: string
  date: string
  createdAt: string
  updatedAt?: string
  consumedAt?: string
  consumedUtcOffsetMinutes?: number
  ownerConfirmedAt?: string
  type: MealType
  /** Local dish code, 'manual_meal', or 'provider' when the dish came from the provider without a local code. */
  dishCode: string
  /** Display label for provider/custom dishes without a local code. */
  dishLabel?: string
  /** Food labels that could not be matched during photo recognition. */
  unmatchedFoods?: string[]
  items: MealItem[]
  /** Small JPEG data URL (thumbnail only). */
  thumb?: string
  /** Key of the full photo in the on-device photo store. */
  photoId?: string
  confidence?: number
  status: MealStatus
  provider?: string
  /** Calls to the provider that failed (answer unusable, provider down, timeout). */
  attempts?: number
  /** Code, not text: 'no_photo' | 'unavailable' | a ResponseErrorCode. */
  lastError?: string
  /** Backoff: the queue does not call the provider for this record before this time (ISO). */
  nextAttemptAt?: string
  /** Where the numbers come from (added in diary v3). */
  nutritionSource?: NutritionSource
  /** When the full photo was removed by the retention rule; the thumbnail stays. */
  photoPurgedAt?: string
}

export type Goals = {
  calories: number
  proteinPercent: number
  fatPercent: number
  carbsPercent: number
}

export type Locale = 'en'

/** A product the user saved (custom form or barcode scan). Lives on the device. */
export type MyProduct = {
  id: string
  label: string
  nutrition: Nutrition
  portion: number
  /** Weight of one piece, grams (optional): enables the "pcs" unit for this product. */
  pieceGrams?: number
  barcode?: string
  createdAt: string
  usedAt?: string
}

export type Theme = 'light' | 'dark' | 'auto'

/** User settings (thresholds come from WHO defaults and can be changed). */
export type Settings = {
  locale?: Locale
  /** Days to keep full photos; null = never delete. */
  photoRetentionDays: number | null
  vegGoal: number
  fiberGoal: number
  saltMax: number
  sugarMax: number
  waterGoal: number
  waterCupMl?: number
  /** Count the whole "produce" category as vegetables/fruit, not only items marked as vegetables. */
  vegCountProduce: boolean
}

export type WaterIntake = {
  id: string
  consumedAt: string
  utcOffsetMinutes: number
  ml: number
  revision: number
  deleted?: true
}

export type BodyLog = {
  /** Water already recorded as a daily total before individual drinks were added. */
  water: Record<string, number>
  waterIntakes?: WaterIntake[]
  weight: Record<string, number>
}
