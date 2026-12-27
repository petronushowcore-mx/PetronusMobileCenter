import {it, expect} from 'vitest'
import {DISHES, getDish, isDishCode} from '@/data/foods'
import {dishItems, sumNutrition} from '@/lib/nutrition'
import {describePhotoToWire} from '@/recognition/describedPhoto'
const rows=[
  ['borscht','Borscht',2710105,350,[20,0.52,0.37,3.9,0.8,2.24,0.052,245]],
  ['plov','Rice pilaf',2709077,300,[137,3.29,3.03,24.1,0.4,0.48,0.444,414]],
  ['blini','Plain crepe',2708342,180,[224,8.85,11.3,22,0.6,4.48,3.44,278]],
] as const
const labels = ['calories','protein','fat','carbs','fiber','sugar','saturatedFat','salt'] as const
for (const [id,label,fdc,grams,measurements] of rows){
  it('uses the exact FDC reference and scales '+id,()=>{
    const row=getDish(id)!
    expect(row.source.ref).toEqual('USDA FDC '+fdc)
    expect(row.name).toEqual(label)
    const portion=sumNutrition(dishItems(id))
    labels.forEach((key,i)=>{
      const value=measurements[i]/(i===7?400:1)
      expect(row.nutrition[key]).toBeCloseTo(value,9)
      expect(portion[key]).toBeCloseTo(value*grams/100,9)
    })
  })
  it('resolves English reference '+id,()=>{
    const wire=describePhotoToWire({kind:'food',dish:label,visibleFoods:[]},'en')
    expect(wire).toMatchObject({dish:{code:id,name:label},items:[{name:label,grams,per100:DISHES[id].nutrition}]})
  })
}
it('keeps all other dish mappings and recipes valid',()=>{
  expect(Object.keys(DISHES)).toHaveLength(105)
  expect(isDishCode('manual_meal')).toBe(true)
  expect(isDishCode('__proto__')).toBe(false)
  for(const [id,dish] of Object.entries(DISHES)){
    expect(dish.id).toBe(id)
    if(dish.recipe?.length)expect(dishItems(id).length).toBe(dish.recipe.length)
  }
})
