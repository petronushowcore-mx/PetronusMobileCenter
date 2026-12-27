import { useMemo, useState } from 'react'
import { Check, Plus, ScanBarcode, Search, Star, Trash2, UtensilsCrossed } from 'lucide-react'
import { DISHES, PRODUCTS } from '@/data/foods'
import { categoryName, dishName, dishSearchText, matches, productName, productSearchText } from '@/data/localize'
import { useI18n } from '@/i18n/context'
import { clampGrams, createItem, emptyNutrition, newId } from '@/lib/nutrition'
import { itemFromMyProduct } from '@/storage/myProducts'
import type { MealItem, MyProduct, Nutrition, Product } from '@/types/nutrition'
import Modal from './Modal'
import WeightInput from './WeightInput'

export type AddTab = 'dish' | 'base' | 'mine' | 'custom'
/** Prefill of the manual form: a scanned barcode (with or without host data). Nothing is added or saved until the user confirms. */
export type CustomPrefill = { name?: string; barcode?: string; nutrition?: Nutrition; portion?: number; implausible?: boolean }
export type SaveMineInput = { label: string; nutrition: Nutrition; portion: number; pieceGrams?: number; barcode?: string }

const DISH_CODES = Object.keys(DISHES).filter((code) => code !== 'manual_meal')
const CUSTOM_KEYS = ['protein', 'fat', 'carbs', 'fiber', 'sugar', 'saturatedFat', 'salt'] as const

export default function AddFoodModal({
  initialTab = 'base',
  initialQuery = '',
  onAdd,
  onPickDish,
  onClose,
  myProducts,
  onSaveMine,
  onRemoveMine,
  scanAvailable,
  scanning = false,
  onScan,
  prefill,
}: {
  initialTab?: AddTab
  initialQuery?: string
  onAdd: (item: MealItem) => void
  onPickDish: (dishCode: string) => void
  onClose: () => void
  myProducts: MyProduct[]
  onSaveMine: (input: SaveMineInput) => MyProduct | null
  onRemoveMine: (id: string) => void
  scanAvailable: boolean
  scanning?: boolean
  onScan: () => void
  prefill?: CustomPrefill
}) {
  const { t, locale, amount } = useI18n()
  const [tab, setTab] = useState<AddTab>(initialTab)
  const [query, setQuery] = useState(initialQuery)
  const [selected, setSelected] = useState<Product | null>(null)
  const [selectedMine, setSelectedMine] = useState<MyProduct | null>(null)
  const [saveToMine, setSaveToMine] = useState(true)
  const [grams, setGrams] = useState(100)
  const [error, setError] = useState('')
  const fromHost = (key: keyof Nutrition) => (prefill?.nutrition ? String(prefill.nutrition[key]) : '')
  const [custom, setCustom] = useState<Record<'name' | 'grams' | 'calories' | 'piece' | (typeof CUSTOM_KEYS)[number], string>>({
    name: prefill?.name ?? '', grams: String(prefill?.portion ? clampGrams(prefill.portion) : 100), calories: fromHost('calories'),
    protein: fromHost('protein'), fat: fromHost('fat'), carbs: fromHost('carbs'), fiber: fromHost('fiber'), sugar: fromHost('sugar'), saturatedFat: fromHost('saturatedFat'), salt: fromHost('salt'),
    piece: '',
  })

  const products = useMemo(() => PRODUCTS.filter((product) => matches(productSearchText(product.id), query))
    .sort((a, b) => productName(a.id, locale).localeCompare(productName(b.id, locale), locale)), [query, locale])
  const dishes = useMemo(() => DISH_CODES.filter((code) => matches(dishSearchText(code), query))
    .sort((a, b) => dishName(a, locale).localeCompare(dishName(b, locale), locale)), [query, locale])

  const mine = useMemo(() => myProducts.filter((product) => matches(`${product.label} ${product.barcode ?? ''}`, query)), [myProducts, query])

  const switchTab = (next: AddTab) => { setTab(next); setError('') }

  const addMine = () => {
    if (!selectedMine) { setError(t('add.errorSelect')); return }
    onAdd(itemFromMyProduct(selectedMine, grams))
    onClose()
  }

  const addSelected = () => {
    if (!selected) { setError(t('add.errorSelect')); return }
    onAdd(createItem(selected, grams))
    onClose()
  }

  const addCustom = () => {
    const weight = Number(custom.grams)
    const calories = Number(custom.calories.replace(',', '.'))
    if (!custom.name.trim() || !Number.isFinite(weight) || weight <= 0 || custom.calories.trim() === '' || !Number.isFinite(calories) || calories < 0 || calories > 1000) {
      setError(t('add.errorCustom'))
      return
    }
    const value = (key: (typeof CUSTOM_KEYS)[number]) => Math.min(100, Math.max(0, Number(custom[key].replace(',', '.')) || 0))
    const nutrition: Nutrition = { ...emptyNutrition(), calories }
    for (const key of CUSTOM_KEYS) nutrition[key] = value(key)
    const label = custom.name.trim().slice(0, 120)
    const pieceValue = Number(custom.piece.replace(',', '.'))
    const pieceGrams = custom.piece.trim() && Number.isFinite(pieceValue) && pieceValue >= 1 && pieceValue <= 3000 ? Math.round(pieceValue) : undefined
    if (custom.piece.trim() && !pieceGrams) { setError(t('add.errorCustom')); return }
    const saved = saveToMine ? onSaveMine({ label, nutrition, portion: clampGrams(weight), pieceGrams, barcode: prefill?.barcode }) : null
    onAdd(saved ? itemFromMyProduct(saved, clampGrams(weight)) : { id: newId('custom'), label, grams: clampGrams(weight), nutrition, source: prefill?.barcode ? 'barcode' : 'custom', barcode: prefill?.barcode, pieceGrams })
    onClose()
  }

  return (
    <Modal title={t('add.title')} description={t('add.description')} onClose={onClose} wide>
      {scanAvailable && <button className="button button-outline button-full scan-button" onClick={onScan} disabled={scanning}><ScanBarcode size={18} /> {scanning ? t('barcode.scanning') : t('barcode.scan')}</button>}
      <div className="segmented segmented-4" role="tablist" aria-label={t('add.tabsLabel')}>
        <button role="tab" aria-selected={tab === 'dish'} className={tab === 'dish' ? 'active' : ''} onClick={() => switchTab('dish')}>{t('add.tabDish')}</button>
        <button role="tab" aria-selected={tab === 'base'} className={tab === 'base' ? 'active' : ''} onClick={() => switchTab('base')}>{t('add.tabBase')}</button>
        <button role="tab" aria-selected={tab === 'mine'} className={tab === 'mine' ? 'active' : ''} onClick={() => switchTab('mine')}>{t('add.tabMine')}</button>
        <button role="tab" aria-selected={tab === 'custom'} className={tab === 'custom' ? 'active' : ''} onClick={() => switchTab('custom')}>{t('add.tabCustom')}</button>
      </div>

      {tab !== 'custom' && (
        <label className="search-field">
          <Search size={19} />
          <span className="visually-hidden">{t('add.searchLabel')}</span>
          <input value={query} onChange={(event) => setQuery(event.target.value)} placeholder={tab === 'dish' ? t('add.searchDishPlaceholder') : tab === 'mine' ? t('add.searchMinePlaceholder') : t('add.searchPlaceholder')} data-autofocus />
        </label>
      )}

      {tab === 'dish' && (
        <div className="product-results dish-results" role="listbox" aria-label={t('add.dishesLabel')}>
          {dishes.map((code) => (
            <button key={code} className="product-result" role="option" aria-selected={false} onClick={() => { onPickDish(code); onClose() }}>
              <span><strong>{dishName(code, locale)}</strong><small>{t('add.dishMeta', { grams: DISHES[code].portion, kcal: Math.round(DISHES[code].nutrition.calories) })}</small></span>
              <span className="product-kcal">{Math.round(DISHES[code].nutrition.calories * DISHES[code].portion / 100)}<small>{t('unit.kcal')}</small></span>
              <UtensilsCrossed size={18} />
            </button>
          ))}
          {!dishes.length && <p className="no-results">{t('add.noDishes')}</p>}
        </div>
      )}

      {tab === 'base' && (
        <div className="add-food-layout">
          <div className="product-results" role="listbox" aria-label={t('add.productsLabel')}>
            {products.map((product) => (
              <button
                key={product.id}
                className={`product-result ${selected?.id === product.id ? 'selected' : ''}`}
                onClick={() => { setSelected(product); setGrams(product.portion); setError('') }}
                role="option"
                aria-selected={selected?.id === product.id}
              >
                <span><strong>{productName(product.id, locale)}</strong><small>{categoryName(product.category, locale)}</small></span>
                <span className="product-kcal">{product.nutrition.calories}<small>{t('unit.kcalPer100')}</small></span>
                {selected?.id === product.id ? <Check size={18} /> : <Plus size={18} />}
              </button>
            ))}
            {!products.length && <p className="no-results">{t('add.noProducts')}</p>}
          </div>
          <div className="selected-product">
            {selected ? (
              <>
                <span className="overline">{t('add.selected')}</span>
                <h3>{productName(selected.id, locale)}</h3>
                <label className="field-label" htmlFor="selected-weight">{t('add.weight')}</label>
                <WeightInput id="selected-weight" value={grams} onCommit={setGrams} label={t('add.weight')} />
                <div className="selected-facts">
                  <span><strong>{Math.round(selected.nutrition.calories * grams / 100)}</strong> {t('unit.kcal')}</span>
                  <span>{t('macro.shortLine', { p: amount(selected.nutrition.protein * grams / 100), f: amount(selected.nutrition.fat * grams / 100), c: amount(selected.nutrition.carbs * grams / 100) })}</span>
                </div>
                <button className="button button-primary button-full" onClick={addSelected}><Plus size={18} /> {t('add.add')}</button>
              </>
            ) : (
              <div className="selected-empty"><Search size={26} /><p>{t('add.selectHint')}</p></div>
            )}
          </div>
        </div>
      )}

      {tab === 'mine' && (
        <div className="add-food-layout">
          <div className="product-results mine-results" role="group" aria-label={t('add.mineLabel')}>
            {mine.map((product) => (
              <div key={product.id} className={`product-result mine-row ${selectedMine?.id === product.id ? 'selected' : ''}`}>
                <button className="mine-pick" aria-pressed={selectedMine?.id === product.id} onClick={() => { setSelectedMine(product); setGrams(product.portion); setError('') }}>
                  <span><strong>{product.label}</strong><small>{product.barcode ? t('add.mineBarcode', { code: product.barcode }) : t('add.mineSaved')}{product.pieceGrams ? ` · ${t('add.minePiece', { grams: product.pieceGrams })}` : ''}</small></span>
                  <span className="product-kcal">{Math.round(product.nutrition.calories)}<small>{t('unit.kcalPer100')}</small></span>
                </button>
                <button className="delete-button" onClick={() => { onRemoveMine(product.id); if (selectedMine?.id === product.id) setSelectedMine(null) }} aria-label={t('add.mineDelete', { name: product.label })}><Trash2 size={16} /></button>
              </div>
            ))}
            {!mine.length && <p className="no-results">{myProducts.length ? t('add.noProducts') : t('add.mineEmpty')}</p>}
          </div>
          <div className="selected-product">
            {selectedMine ? (
              <>
                <span className="overline">{t('add.selected')}</span>
                <h3>{selectedMine.label}</h3>
                <label className="field-label" htmlFor="mine-weight">{t('add.weight')}</label>
                <WeightInput id="mine-weight" value={grams} onCommit={setGrams} label={t('add.weight')} />
                <div className="selected-facts"><span><strong>{Math.round(selectedMine.nutrition.calories * grams / 100)}</strong> {t('unit.kcal')}</span></div>
                <button className="button button-primary button-full" onClick={addMine}><Plus size={18} /> {t('add.add')}</button>
              </>
            ) : (
              <div className="selected-empty"><Star size={26} /><p>{t('add.mineHint')}</p></div>
            )}
          </div>
        </div>
      )}

      {tab === 'custom' && (
        <div className="custom-form">
          <p className="form-hint">{prefill?.barcode ? t(prefill.nutrition ? 'barcode.found' : 'barcode.notFound', { code: prefill.barcode }) : t('add.customHint')}</p>
          {prefill?.implausible && <p className="form-warning field-span" role="alert" data-testid="implausible">{t('barcode.implausible')}</p>}
          <label className="field-group field-span"><span>{t('add.customName')}</span><input className="text-input" maxLength={120} value={custom.name} onChange={(event) => setCustom({ ...custom, name: event.target.value })} placeholder={t('add.customNamePlaceholder')} data-autofocus /></label>
          <label className="field-group"><span>{t('add.customGrams')}</span><input className="text-input" inputMode="numeric" value={custom.grams} onChange={(event) => setCustom({ ...custom, grams: event.target.value.replace(/[^\d]/g, '') })} /></label>
          <label className="field-group"><span>{t('add.customKcal')}</span><input className="text-input" inputMode="decimal" value={custom.calories} onChange={(event) => setCustom({ ...custom, calories: event.target.value })} placeholder="0" /></label>
          {CUSTOM_KEYS.map((key) => (
            <label className="field-group" key={key}><span>{t(`nutrient.${key}` as const)}</span><input className="text-input" inputMode="decimal" value={custom[key]} onChange={(event) => setCustom({ ...custom, [key]: event.target.value })} placeholder="0" /></label>
          ))}
          <label className="field-group"><span>{t('add.customPiece')}</span><input className="text-input custom-piece" inputMode="numeric" value={custom.piece} onChange={(event) => setCustom({ ...custom, piece: event.target.value.replace(/[^\d]/g, '') })} placeholder="-" /></label>
          <label className="check-row field-span"><input type="checkbox" checked={saveToMine} onChange={(event) => setSaveToMine(event.target.checked)} /> <span>{t('add.saveToMine')}</span></label>
          <button className="button button-primary field-span" onClick={addCustom}><Plus size={18} /> {t('add.customAdd')}</button>
        </div>
      )}
      {error && <p className="form-error" role="alert">{error}</p>}
    </Modal>
  )
}
