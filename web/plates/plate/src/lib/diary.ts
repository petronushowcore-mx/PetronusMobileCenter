import { publishDiaryPhoto } from './photoStore'
import { DiaryConflict, STATE_KEY, withDiaryLock, writeStoredState, type StorageLike } from './storage'
import type { Meal, StoredState } from '@/types/nutrition'

export const upsertMeal = (meals: Meal[], meal: Meal): Meal[] => {
  const index = meals.findIndex((entry) => entry.id === meal.id)
  if (index < 0) return [...meals, meal]
  const next = [...meals]
  next[index] = meal
  return next
}

export const persistDiary = async (
  storage: StorageLike,
  state: StoredState,
  expected: string | null,
  newPhoto?: { id: string; image: string },
) => withDiaryLock(async () => {
  if (storage.getItem(STATE_KEY) !== expected) throw new DiaryConflict()
  // Only new photos use this path. An edit reuses its already committed image.
  const publish = () => writeStoredState(storage, state, expected)
  return newPhoto ? publishDiaryPhoto(newPhoto, publish, storage) : publish()
})
