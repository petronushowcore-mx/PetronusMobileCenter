import { ArrowRight, Info, Leaf, Scale, Settings2, ShieldCheck } from 'lucide-react'
import { useI18n } from '@/i18n/context'
import { macroTargets } from '@/lib/nutrition'
import type { Goals, Settings } from '@/types/nutrition'

/** Plain-text references: inside MCC (WebView, often offline) external links are useless, so the address is shown as text. */
const SOURCES = [
  { key: 'estimates', url: '' },
  { key: 'who', url: 'who.int/news-room/fact-sheets/detail/healthy-diet' },
  { key: 'whoCarbs', url: 'who.int (2023, fats and carbohydrates guideline)' },
  { key: 'fndds', url: 'fdc.nal.usda.gov (2710105, 2709077, 2708342)' },
] as const

export default function GuideView({ goals, settings, threshold, providerReady, onOpenGoals, onNewAnalysis }: { goals: Goals; settings: Settings; threshold: number; providerReady: boolean; onOpenGoals: () => void; onNewAnalysis: () => void }) {
  const { t } = useI18n()
  const targets = macroTargets(goals)
  return (
    <main className="guide-page page-shell">
      <section className="page-intro guide-intro">
        <div><span className="overline">{t('guide.overline')}</span><h1>{t('guide.title')}</h1><p>{t('guide.subtitle')}</p></div>
        <button className="button button-outline" onClick={onOpenGoals}><Settings2 size={18} /> {t('guide.changeGoal')}</button>
      </section>

      <section className="personal-goals">
        <div className="personal-goals-heading"><span className="overline">{t('guide.yourSettings')}</span><h2>{goals.calories} <small>{t('guide.kcalPerDay')}</small></h2><p>{t('guide.split')}</p></div>
        <div className="goal-macro protein"><span>{t('macro.protein')}</span><strong>{targets.protein} {t('unit.g')}</strong><div className="goal-percent">{goals.proteinPercent}%</div></div>
        <div className="goal-macro fat"><span>{t('macro.fat')}</span><strong>{targets.fat} {t('unit.g')}</strong><div className="goal-percent">{goals.fatPercent}%</div></div>
        <div className="goal-macro carbs"><span>{t('macro.carbs')}</span><strong>{targets.carbs} {t('unit.g')}</strong><div className="goal-percent">{goals.carbsPercent}%</div></div>
      </section>

      <section className="recommendations-section">
        <div className="section-title-row"><div><span className="overline">{t('guide.whoOverline')}</span><h2>{t('guide.whoTitle')}</h2></div></div>
        <div className="recommendation-grid">
          <article className="recommendation-card"><div className="recommendation-icon"><Leaf size={22} /></div><strong>≥ {settings.vegGoal} {t('unit.g')}</strong><h3>{t('guide.vegTitle')}</h3><p>{t('guide.vegBody')}</p></article>
          <article className="recommendation-card"><div className="recommendation-icon"><span className="fiber-symbol">≋</span></div><strong>≥ {settings.fiberGoal} {t('unit.g')}</strong><h3>{t('guide.fiberTitle')}</h3><p>{t('guide.fiberBody')}</p></article>
          <article className="recommendation-card"><div className="recommendation-icon"><Scale size={22} /></div><strong>&lt; 5 {t('unit.g')}</strong><h3>{t('guide.saltTitle')}</h3><p>{t('guide.saltBody')}</p></article>
          <article className="recommendation-card"><div className="recommendation-icon"><span className="sugar-symbol">%</span></div><strong>&lt; 10%</strong><h3>{t('guide.sugarTitle')}</h3><p>{t('guide.sugarBody')}</p></article>
          <article className="recommendation-card"><div className="recommendation-icon"><span className="fat-symbol">◒</span></div><strong>≤ 30%</strong><h3>{t('guide.fatTitle')}</h3><p>{t('guide.fatBody')}</p></article>
        </div>
        <p className="sugar-note"><Info size={16} /> {t('guide.sugarNote')}</p>
      </section>

      <div className="method-grid">
        <section className="method-section">
          <span className="overline">{t('guide.methodOverline')}</span>
          <h2>{t('guide.methodTitle')}</h2>
          <ol className="method-list">
            <li><span>1</span><div><strong>{t('guide.step1Title')}</strong><p>{t('guide.step1Body')}</p></div></li>
            <li><span>2</span><div><strong>{t('guide.step2Title')}</strong><p>{t('guide.step2Body', { percent: Math.round(threshold * 100) })}</p></div></li>
            <li><span>3</span><div><strong>{t('guide.step3Title')}</strong><p>{t('guide.step3Body')}</p></div></li>
          </ol>
          <p className="provider-state">{providerReady ? t('guide.providerReady') : t('guide.providerMissing')}</p>
        </section>
        <section className="method-section limitations-section">
          <span className="overline">{t('guide.limitsOverline')}</span>
          <h2>{t('guide.limitsTitle')}</h2>
          <ul className="limitations-list">
            <li>{t('guide.limit1')}</li>
            <li>{t('guide.limit2')}</li>
            <li>{t('guide.limit3')}</li>
            <li>{t('guide.limit4')}</li>
          </ul>
          <div className="privacy-card"><ShieldCheck size={24} /><div><strong>{t('guide.privacyTitle')}</strong><p>{t('guide.privacyBody')}</p></div></div>
        </section>
      </div>

      <section className="sources-section"><div><span className="overline">{t('guide.sourcesOverline')}</span><h2>{t('guide.sourcesTitle')}</h2></div><div className="source-links">{SOURCES.map((source) => (
        <div className="source-text" key={source.key}><strong>{t(`source.ref.${source.key}` as const)}</strong>{source.url && <span>{source.url}</span>}</div>
      ))}</div></section>
      <button className="guide-cta button button-primary" onClick={onNewAnalysis}>{t('guide.cta')} <ArrowRight size={18} /></button>
    </main>
  )
}
