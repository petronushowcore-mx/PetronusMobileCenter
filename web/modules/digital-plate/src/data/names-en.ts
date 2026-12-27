import { table } from '@/lib/table'
import type { ProductCategory } from '@/types/nutrition'

export const PRODUCT_NAMES_EN: Record<string, string> = table({
  chicken: 'Chicken breast', turkey: 'Turkey', beef: 'Beef', pork: 'Pork', bacon: 'Bacon', salmon: 'Salmon', tuna: 'Tuna',
  whitefish: 'White fish', shrimp: 'Shrimp', mussels: 'Mussels', squid: 'Squid', crab: 'Crab meat', lobster: 'Lobster',
  clam: 'Clams', octopus: 'Octopus', porkribs: 'Pork ribs', beefrib: 'Beef rib (ribeye)', beeflean: 'Lean beef (tenderloin)',
  chickenwing: 'Chicken wings, skin on', tunaraw: 'Raw tuna', squidraw: 'Raw squid', gravy: 'Meat gravy', broth: 'Broth',
  duck: 'Duck', egg: 'Egg', tofu: 'Tofu', edamame: 'Edamame', beans: 'Beans', lentils: 'Lentils', chickpeas: 'Chickpeas',
  rice: 'Boiled rice', pasta: 'Boiled pasta', noodles: 'Noodles', potato: 'Potato', fries: 'French fries',
  bread: 'Bread / croutons', wholebread: 'Wholegrain bread', bun: 'Bun', tortilla: 'Tortilla', flour: 'Flour / dough',
  oats: 'Dry oats', granola: 'Granola', cheese: 'Cheese', mozzarella: 'Mozzarella', parmesan: 'Parmesan', feta: 'Feta',
  creamcheese: 'Cream cheese', milk: 'Milk', yogurt: 'Plain yogurt', greekyogurt: 'Greek yogurt', cream: 'Cream',
  butter: 'Butter', oil: 'Olive oil', mayo: 'Mayonnaise dressing', sauce: 'Dish sauce', soy: 'Soy sauce',
  lettuce: 'Lettuce', tomato: 'Tomatoes', cucumber: 'Cucumber', vegetables: 'Mixed vegetables', beet: 'Beetroot',
  carrot: 'Carrot', cabbage: 'Cabbage', onion: 'Onion', mushrooms: 'Mushrooms', seaweed: 'Seaweed', avocado: 'Avocado',
  apple: 'Apple', banana: 'Banana', strawberry: 'Strawberry', olives: 'Olives', nuts: 'Nuts', sugar: 'Sugar', honey: 'Honey',
  chocolate: 'Chocolate', icecream: 'Ice cream', whippedcream: 'Whipped cream',
})

export const DISH_NAME_EN_OVERRIDES: Record<string, string> = table({
  manual_meal: 'My meal',
  borscht: 'Borscht',
  plov: 'Rice pilaf',
  blini: 'Plain crepe',
})

export const CATEGORY_NAMES: Record<ProductCategory, { en: string }> = table({
  protein: { en: 'Protein' },
  bakery: { en: 'Bakery' },
  side: { en: 'Sides' },
  breakfast: { en: 'Breakfast' },
  snacks: { en: 'Snacks' },
  dairy: { en: 'Dairy' },
  produce: { en: 'Vegetables and fruit' },
  sweets: { en: 'Sweets' },
  sauces: { en: 'Sauces' },
})

/** Search synonyms (lower case), used by the product and dish search. */
export const PRODUCT_TAGS: Record<string, string> = table({
  cheese: 'cheese', mozzarella: 'cheese', parmesan: 'cheese', feta: 'cheese feta', creamcheese: 'cheese mascarpone',
  chicken: 'poultry', turkey: 'poultry', duck: 'poultry', chickenwing: 'poultry',
  salmon: 'fish', tuna: 'fish', tunaraw: 'fish', whitefish: 'fish cod',
  shrimp: 'seafood', mussels: 'seafood', squid: 'seafood', squidraw: 'seafood',
  crab: 'seafood', lobster: 'seafood', clam: 'seafood', octopus: 'seafood',
  beef: 'meat', beeflean: 'meat', beefrib: 'meat', pork: 'meat', porkribs: 'meat', bacon: 'meat',
  yogurt: 'kefir dairy', greekyogurt: 'dairy', milk: 'dairy',
  oil: 'fat sunflower', butter: 'fat', mayo: 'sauce',
})
