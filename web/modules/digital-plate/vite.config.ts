import { readFileSync } from 'node:fs'
import path from 'path'
import react from '@vitejs/plugin-react'
import { defineConfig, type Plugin } from 'vitest/config'
import { createLocalFeedbackPlugin } from './tools/localFeedback'
import { createLocalSpeechPlugin } from './tools/localSpeech'

/**
 * Content-Security-Policy for the production page. Only in the build: the dev server needs inline scripts for HMR.
 * Everything is local: no CDN, no external connections, no frames, no plugins.
 */
export const CSP = [
  "default-src 'self'",
  "script-src 'self'",
  "style-src 'self' 'unsafe-inline'",
  "img-src 'self' data: blob:",
  "font-src 'self'",
  "connect-src 'self'",
  "object-src 'none'",
  "frame-src 'none'",
  "base-uri 'none'",
  "form-action 'none'",
].join('; ')

const cspPlugin = (): Plugin => ({
  name: 'tarelka-csp',
  apply: 'build',
  transformIndexHtml: (html) => html.replace('<meta charset="UTF-8" />', `<meta charset="UTF-8" />\n    <meta http-equiv="Content-Security-Policy" content="${CSP}" />`),
  generateBundle() {
    this.emitFile({ type: 'asset', fileName: 'CREDITS.md', source: readFileSync(path.resolve(__dirname, 'CREDITS.md')) })
  },
})

// https://vite.dev/config/
export default defineConfig({
  base: './',
  plugins: [react(), cspPlugin(), createLocalSpeechPlugin(), createLocalFeedbackPlugin()],
  // No data: URIs for fonts/images, so the CSP can stay strict (font-src 'self').
  build: { assetsInlineLimit: 0, license: { fileName: 'DEPENDENCY-LICENSES.md' } },
  server: { port: 3000 },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  test: {
    include: ['tests/**/*.test.ts'],
    environment: 'node',
  },
})
