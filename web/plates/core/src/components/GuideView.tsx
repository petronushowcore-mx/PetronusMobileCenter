import { ArrowRight, ExternalLink, Info, Leaf, Scale, Settings2, ShieldCheck } from 'lucide-react'
import { macroTargets } from '@/lib/nutrition'
import type { Goals } from '@/types/nutrition'

const WHO_URL = 'https://www.who.int/news-room/fact-sheets/detail/healthy-diet'
const WHO_CARBS_URL = 'https://www.who.int/news/item/17-07-2023-who-updates-guidelines-on-fats-and-carbohydrates'

export default function GuideView({ goals, onOpenGoals, onNewAnalysis }: { goals: Goals; onOpenGoals: () => void; onNewAnalysis: () => void }) {
  const targets = macroTargets(goals)
  return (
    <main className="guide-page page-shell">
      <section className="page-intro guide-intro">
        <div><span className="overline">HOW IT WORKS</span><h1>Understanding your<br />daily targets</h1><p>The app estimates your dietary intake. Consult a doctor or dietitian for medical advice.</p></div>
        <button className="button button-outline" onClick={onOpenGoals}><Settings2 size={18} /> Edit my targets</button>
      </section>

      <section className="personal-goals">
        <div className="personal-goals-heading"><span className="overline">YOUR SETTINGS</span><h2>{goals.calories} <small>kcal per day</small></h2><p>Share of energy from protein, fat and carbohydrates</p></div>
        <div className="goal-macro protein"><span>Protein</span><strong>{targets.protein} g</strong><div className="goal-percent">{goals.proteinPercent}%</div></div>
        <div className="goal-macro fat"><span>Fat</span><strong>{targets.fat} g</strong><div className="goal-percent">{goals.fatPercent}%</div></div>
        <div className="goal-macro carbs"><span>Carbohydrates</span><strong>{targets.carbs} g</strong><div className="goal-percent">{goals.carbsPercent}%</div></div>
      </section>

      <section className="recommendations-section">
        <div className="section-title-row"><div><span className="overline">WHO GUIDELINES</span><h2>Adult reference values</h2></div><a className="source-link" href={WHO_URL} target="_blank" rel="noreferrer">Source <ExternalLink size={16} /></a></div>
        <div className="recommendation-grid">
          <article className="recommendation-card"><div className="recommendation-icon"><Leaf size={22} /></div><strong>≥ 400 g</strong><h3>Fruit and vegetables</h3><p>Daily, excluding potatoes and other starchy roots.</p></article>
          <article className="recommendation-card"><div className="recommendation-icon"><span className="fiber-symbol">≋</span></div><strong>≥ 25 g</strong><h3>Naturally occurring fibre</h3><p>From whole grains, vegetables, fruit and pulses.</p><a href={WHO_CARBS_URL} target="_blank" rel="noreferrer">2023 guideline <ExternalLink size={14} /></a></article>
          <article className="recommendation-card"><div className="recommendation-icon"><Scale size={22} /></div><strong>&lt; 5 g</strong><h3>Salt per day</h3><p>Equivalent to less than 2 g of sodium. Iodised salt is recommended.</p></article>
          <article className="recommendation-card"><div className="recommendation-icon"><span className="sugar-symbol">%</span></div><strong>&lt; 10%</strong><h3>Free sugars</h3><p>Of dietary energy. Reducing this to 5% may offer further benefits.</p></article>
          <article className="recommendation-card"><div className="recommendation-icon"><span className="fat-symbol">◒</span></div><strong>≤ 30%</strong><h3>Fat</h3><p>Of total energy. Saturated fat should supply less than 10% and trans fat less than 1%.</p></article>
        </div>
        <p className="sugar-note"><Info size={16} /> The diary reports total sugar from reference data. Free sugars include added sugar, honey, syrups and fruit juices.</p>
      </section>

      <div className="method-grid">
        <section className="method-section">
          <span className="overline">HOW WE CALCULATE</span>
          <h2>How portions are estimated</h2>
          <ol className="method-list">
            <li><span>1</span><div><strong>Recognition</strong><p>In the standalone browser edition, the Swin model compares your photo with 101 Food-101 categories. Below 45% confidence, you choose the dish before calories are added.</p></div></li>
            <li><span>2</span><div><strong>Typical ingredients</strong><p>An approximate recipe divides the total across ingredients. Remove or add foods to match your meal.</p></div></li>
            <li><span>3</span><div><strong>Weight and nutrients</strong><p>Calories and nutrients come from the reference data for the dish. Changing the portion scales your ingredients and preserves your edits.</p></div></li>
          </ol>
          <a className="source-link" href="https://huggingface.co/onnx-community/swin-finetuned-food101-ONNX" target="_blank" rel="noreferrer">Model and Apache 2.0 licence <ExternalLink size={16} /></a>
        </section>
        <section className="method-section limitations-section">
          <span className="overline">LIMITATIONS</span>
          <h2>What to check</h2>
          <ul className="limitations-list">
            <li>A single photo without a scale cannot reliably show volume or density.</li>
            <li>Added oil, sugar, sauces and preparation methods may be invisible.</li>
            <li>The model can misidentify mixed or uncommon dishes.</li>
            <li>Values vary by product. Check packaging for labelled foods.</li>
          </ul>
          <div className="privacy-card"><ShieldCheck size={24} /><div><strong>How photos are used</strong><p>In PMC, add ingredients manually and attach a photo if you like. Only the standalone browser edition can download the Food-101 model from Hugging Face. After that, the cached model may work offline. The browser stores diary text in localStorage and photos in IndexedDB.</p></div></div>
        </section>
      </div>

      <section className="sources-section"><div><span className="overline">DATA SOURCES</span><h2>Check the references</h2></div><div className="source-links"><a href="https://fdc.nal.usda.gov/" target="_blank" rel="noreferrer"><strong>USDA FoodData Central</strong><span>Typical nutritional values</span><ExternalLink size={17} /></a><a href={WHO_URL} target="_blank" rel="noreferrer"><strong>World Health Organization</strong><span>Healthy diet</span><ExternalLink size={17} /></a></div></section>
      <button className="guide-cta button button-primary" onClick={onNewAnalysis}>Try analysis <ArrowRight size={18} /></button>
    </main>
  )
}
