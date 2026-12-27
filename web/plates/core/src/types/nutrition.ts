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

export type Product = {
  id: string
  name: string
  category: string
  portion: number
  nutrition: Nutrition
  isVeg?: boolean
}

export type RecipePart = {
  productId: string
  share: number
}

export type Dish = {
  id: string
  name: string
  portion: number
  nutrition: Nutrition
  recipe?: RecipePart[]
}

export type MealItem = {
  id: string
  productId?: string
  name: string
  grams: number
  nutrition: Nutrition
  /** Present on new custom items. Absence preserves older, ambiguous zero values. */
  missingNutrients?: Array<Exclude<keyof Nutrition, 'calories'>>
  source: 'recipe' | 'manual' | 'custom'
}

export type Meal = {
  id: string
  date: string
  /** UTC offset of local midnight, in minutes east of UTC. Older entries lack it. */
  dayOffsetMinutes?: number
  createdAt: string
  type: 'Breakfast' | 'Lunch' | 'Dinner' | 'Snack'
  name: string
  items: MealItem[]
  /** IndexedDB key for the photo blob. */
  photoId?: string
  /** Used only to migrate older entries containing data URLs. */
  image?: string
  confidence?: number
}

export type Goals = {
  calories: number
  proteinPercent: number
  fatPercent: number
  carbsPercent: number
}

export type StoredState = {
  schemaVersion: 2
  meals: Meal[]
  goals: Goals
}

export type Prediction = {
  label: string
  score: number
}
