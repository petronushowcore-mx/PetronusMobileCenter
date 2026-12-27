import type { RecognitionAlternative, RecognitionResult, ResponseErrorCode } from '@/recognition/types'
import type { MealItem, MealStatus, MealType } from './nutrition'

export type Draft = {
  /** Id of the saved meal being edited, null for a new one. */
  mealId: string | null
  photo: string | null
  thumb: string | null
  photoId: string | null
  dishCode: string | null
  dishLabel?: string
  unmatchedFoods?: string[]
  items: MealItem[]
  portion: number
  mealType: MealType
  date: string
  consumedTime?: string
  recordedIntake?: { date: string; consumedAt: string; utcOffsetMinutes: number }
  createdAt?: string
  confidence?: number
  provider?: string
  /** Low-confidence answer waiting for the user's decision; nothing is counted until it is accepted. */
  review: RecognitionResult | null
  alternatives: RecognitionAlternative[]
  originalStatus?: MealStatus
}

/** detailKey is a code with an i18n text (error.detail.*), never a technical message. */
export type AnalysisError = { key: 'photo' | 'sample' | 'response' | 'failed' | 'not_food' | 'unrecognized'; detailKey?: ResponseErrorCode | 'unknown' }
