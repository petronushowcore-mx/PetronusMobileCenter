import { useMemo, useState } from 'react'
import { Check, Plus, Search } from 'lucide-react'
import { PRODUCTS } from '@/data/foods'
import { createItem, emptyNutrition, formatAmount, formatCalories } from '@/lib/nutrition'
import { customFoodError, isFiniteInRange, LIMITS } from '@/lib/validation'
import type { MealItem, Nutrition, Product } from '@/types/nutrition'
import LabelFoodForm from './LabelFoodForm'
import Modal from './Modal'

const CUSTOM_NUTRIENTS = ['calories', 'protein', 'fat', 'carbs', 'fiber', 'sugar', 'saturatedFat', 'salt'] as const

export default function AddFoodModal({
  onAdd,
  onClose,
}: {
  onAdd: (item: MealItem) => void
  onClose: () => void
}) {
  const [tab, setTab] = useState<'base' | 'custom' | 'label'>('base')
  const [query, setQuery] = useState('')
  const [selected, setSelected] = useState<Product | null>(null)
  const [weightDraft, setWeightDraft] = useState('100')
  const grams = Number(weightDraft)
  const [error, setError] = useState('')
  const [custom, setCustom] = useState({
    name: '', grams: '100', calories: '', protein: '', fat: '', carbs: '', fiber: '', sugar: '', saturatedFat: '', salt: '',
  })

  const filtered = useMemo(() => {
    const normalized = query.trim().toLocaleLowerCase('en')
    return PRODUCTS.filter((product) => !normalized || `${product.name} ${product.category}`.toLocaleLowerCase('en').includes(normalized))
  }, [query])
  const previewGrams = isFiniteInRange(grams, LIMITS.minGrams, LIMITS.maxGrams) ? grams : 0

  const selectProduct = (product: Product) => {
    setSelected(product)
    setWeightDraft(String(product.portion))
    setError('')
  }

  const addSelected = () => {
    if (!selected || !isFiniteInRange(grams, LIMITS.minGrams, LIMITS.maxGrams)) {
      setError(`Choose a food and enter a weight from ${LIMITS.minGrams} to ${LIMITS.maxGrams} g`)
      return
    }
    onAdd(createItem(selected, grams))
    onClose()
  }

  const updateCustom = (key: keyof typeof custom, value: string) => {
    setCustom((current) => ({ ...current, [key]: value }))
  }

  const addCustom = () => {
    const weight = Number(custom.grams)
    const name = custom.name.trim()
    if (!name || name.length > LIMITS.maxFoodNameLength || !isFiniteInRange(weight, LIMITS.minGrams, LIMITS.maxGrams)) {
      setError(`Enter a name of up to ${LIMITS.maxFoodNameLength} characters and a weight from ${LIMITS.minGrams} to ${LIMITS.maxGrams} g`)
      return
    }
    const nutrition: Nutrition = emptyNutrition()
    const missingNutrients: NonNullable<MealItem['missingNutrients']> = []
    for (const key of CUSTOM_NUTRIENTS) {
      const raw = custom[key].trim()
      if (key === 'calories' && !raw) {
        setError('Enter calories per 100 g')
        return
      }
      if (!raw && key !== 'calories') missingNutrients.push(key)
      const value = raw ? Number(raw) : 0
      const max = key === 'calories' ? LIMITS.maxCaloriesPer100 : LIMITS.maxNutrientPer100
      if (!isFiniteInRange(value, 0, max)) {
        setError(`Values per 100 g must be finite numbers from 0 to ${max}`)
        return
      }
      nutrition[key] = value
    }
    const issue = customFoodError(nutrition)
    if (issue) {
      setError(issue)
      return
    }
    onAdd({
      id: `custom-${Date.now()}`,
      name,
      grams: weight,
      nutrition,
      source: 'custom',
      missingNutrients,
    })
    onClose()
  }

  return (
    <Modal title="Add food" description="Add to a dish or as a separate part of a meal" onClose={onClose} wide>
      <div className="segmented" role="tablist" aria-label="Entry method">
        <button role="tab" aria-selected={tab === 'base'} className={tab === 'base' ? 'active' : ''} onClick={() => { setTab('base'); setError('') }}>Catalogue</button>
        <button role="tab" aria-selected={tab === 'custom'} className={tab === 'custom' ? 'active' : ''} onClick={() => { setTab('custom'); setError('') }}>Custom food</button>
        <button role="tab" aria-selected={tab === 'label'} className={tab === 'label' ? 'active' : ''} onClick={() => { setTab('label'); setError('') }}>From label</button>
      </div>

      {tab === 'base' ? (
        <div className="add-food-layout">
          <div>
            <label className="search-field">
              <Search size={19} />
              <input value={query} onChange={(event) => setQuery(event.target.value)} placeholder="Try chicken or rice" autoFocus />
            </label>
            <div className="product-results" role="listbox" aria-label="Foods">
              {filtered.map((product) => (
                <button
                  key={product.id}
                  className={`product-result ${selected?.id === product.id ? 'selected' : ''}`}
                  onClick={() => selectProduct(product)}
                  role="option"
                  aria-selected={selected?.id === product.id}
                >
                  <span><strong>{product.name}</strong><small>{product.category}</small></span>
                  <span className="product-kcal">{product.nutrition.calories}<small>kcal / 100 g</small></span>
                  {selected?.id === product.id ? <Check size={18} /> : <Plus size={18} />}
                </button>
              ))}
              {!filtered.length && <p className="no-results">No matches. Add your own food on the Custom food tab.</p>}
            </div>
          </div>
          <div className="selected-product">
            {selected ? (
              <>
                <span className="overline">SELECTED</span>
                <h3>{selected.name}</h3>
                <label className="field-label" htmlFor="selected-weight">Weight, g</label>
                <input id="selected-weight" className="text-input" type="number" min={LIMITS.minGrams} max={LIMITS.maxGrams} step="any" value={weightDraft} onChange={(event) => setWeightDraft(event.target.value)} />
                <div className="selected-facts">
                  <span><strong>{formatCalories(selected.nutrition.calories * previewGrams / 100)}</strong> kcal</span>
                  <span>P {formatAmount(selected.nutrition.protein * previewGrams / 100)} · F {formatAmount(selected.nutrition.fat * previewGrams / 100)} · C {formatAmount(selected.nutrition.carbs * previewGrams / 100)}</span>
                </div>
                <button className="button button-primary button-full" onClick={addSelected}><Plus size={18} /> Add</button>
              </>
            ) : (
              <div className="selected-empty"><Search size={26} /><p>Choose a food from the list. You can adjust the weight before adding it.</p></div>
            )}
          </div>
        </div>
      ) : tab === 'custom' ? (
        <div className="custom-form">
          <p className="form-hint">Enter the values per 100 g from the packaging. Leave missing values blank. Only enter 0 when the value is known to be zero.</p>
          <label className="field-group field-span"><span>Name *</span><input className="text-input" value={custom.name} maxLength={LIMITS.maxFoodNameLength} onChange={(event) => updateCustom('name', event.target.value)} placeholder="For example, homemade granola" autoFocus /></label>
          <label className="field-group"><span>Portion weight, g *</span><input className="text-input" type="number" min={LIMITS.minGrams} max={LIMITS.maxGrams} step="any" value={custom.grams} onChange={(event) => updateCustom('grams', event.target.value)} /></label>
          <label className="field-group"><span>kcal per 100 g *</span><input className="text-input" type="number" min="0" max={900} step="any" value={custom.calories} onChange={(event) => updateCustom('calories', event.target.value)} placeholder="—" /></label>
          {(['protein', 'fat', 'carbs', 'fiber', 'sugar', 'saturatedFat', 'salt'] as const).map((key) => (
            <label className="field-group" key={key}><span>{{ protein: 'Protein, g', fat: 'Fat, g', carbs: 'Carbohydrates, g', fiber: 'Fibre, g', sugar: 'Sugar, g', saturatedFat: 'Saturated fat, g', salt: 'Salt, g' }[key]}</span><input className="text-input" type="number" min="0" max={100} step="any" value={custom[key]} onChange={(event) => updateCustom(key, event.target.value)} placeholder="—" /></label>
          ))}
          <button className="button button-primary field-span" onClick={addCustom}><Plus size={18} /> Add custom food</button>
        </div>
      ) : (
        <LabelFoodForm onAdd={onAdd} onClose={onClose} />
      )}
      {error && <p className="form-error" role="alert">{error}</p>}
    </Modal>
  )
}
