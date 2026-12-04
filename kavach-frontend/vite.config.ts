/// <reference types="vitest/config" />
import { defineConfig } from 'vite'
import { configDefaults } from 'vitest/config'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'
import { readFileSync } from 'node:fs'

const { version } = JSON.parse(readFileSync('./package.json', 'utf-8')) as { version: string }

export default defineConfig({
  define: {
    __APP_VERSION__: JSON.stringify(version),
  },
  plugins: [react(), tailwindcss()],
  build: {
    // Kavach is served from the user's own machine (localhost), so one ~600 KB
    // bundle loads instantly and code-splitting would buy nothing. Raised only so
    // the default 500 KB advisory stops printing [ERROR] lines in the Maven build.
    // Revisit if the bundle grows well past this. pdf.js (~440 KB) is the exception: it is
    // loaded on demand by the document viewer (lib/pdfjs.ts) and is its own chunk.
    chunkSizeWarningLimit: 800,
    // The CSP (default-src 'self') blocks data: URIs, which is what Vite inlines for
    // assets under 4 KB. Emit every asset as a file.
    assetsInlineLimit: 0,
  },
  server: {
    proxy: {
      '/api': {
        target: 'https://localhost:8080',
        secure: false,
      },
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    // Playwright browser runs live in e2e/ (npm run screenshots); keep them out of Vitest.
    exclude: [...configDefaults.exclude, 'e2e/**'],
  },
})
