# Sources and licences

- The host (MCC) connects a cloud recognition provider through the adapter in `src/recognition`. This package includes no model. Food-101 was removed in version 0.2.0.
- Nutritional values vary by recipe. The catalogue uses typical estimates for most ingredients and dishes.
- Three entries use [USDA FoodData Central](https://fdc.nal.usda.gov/download-datasets/) data from the Food and Nutrient Database for Dietary Studies 2021–2023 ([CC0 1.0](https://fdc.nal.usda.gov/api-guide/)). Values are per 100 g. Salt in grams is [sodium in milligrams divided by 400](https://www.who.int/news-room/fact-sheets/detail/sodium-reduction).
  - Borscht · [Soup, borscht (FDC 2710105)](https://fdc.nal.usda.gov/food-details/2710105/nutrients)
  - Rice pilaf · [Rice pilaf (FDC 2709077)](https://fdc.nal.usda.gov/food-details/2709077/nutrients)
  - Plain crepe · [Crepe, plain (FDC 2708342)](https://fdc.nal.usda.gov/food-details/2708342/nutrients)
- Dietary guidance comes from the World Health Organization’s [Healthy diet](https://www.who.int/news-room/fact-sheets/detail/healthy-diet) and the carbohydrate update of 17 July 2023.
- The sample photo `public/sample-caesar.jpg` is [Caesar salad](https://commons.wikimedia.org/wiki/File:Caesar-salad.jpg) by TELLURIDE 749 (Telluride), licensed under [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0).
- Fontsource distributes Manrope and Unbounded under the SIL Open Font License 1.1.
- Lucide icons use the ISC License.
- Zod data validation uses the MIT License.
- The web build includes dependency licences in `DEPENDENCY-LICENSES.md`.
