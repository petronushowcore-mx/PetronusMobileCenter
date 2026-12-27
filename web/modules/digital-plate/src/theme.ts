import type { Theme } from '@/types/nutrition'

/** Effective theme: explicit host choice wins; 'auto' follows the system (prefers-color-scheme). */
export const resolveTheme = (theme: Theme, prefersDark: boolean): 'light' | 'dark' => (theme === 'auto' ? (prefersDark ? 'dark' : 'light') : theme)

export const applyTheme = (effective: 'light' | 'dark') => {
  const root = document.documentElement
  root.dataset.theme = effective
  root.style.colorScheme = effective
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', effective === 'dark' ? '#131a16' : '#f4f6ee')
}
