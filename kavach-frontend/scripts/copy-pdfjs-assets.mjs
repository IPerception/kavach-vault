// Copies the pdf.js files that must be served same-origin into public/pdfjs/ (gitignored,
// regenerated before every dev run and build):
//   pdf.worker.min.mjs  the worker (CSP: default-src 'self' covers workers, so no blob:/worker-src)
//   cmaps/              character maps for CJK and other predefined-encoding PDFs
//   standard_fonts/     substitutes for the 14 standard PDF fonts that are not embedded
// Wasm and ICC data are deliberately not copied: the viewer runs pdf.js with useWasm:false
// (see src/lib/pdfjs.ts), so no 'wasm-unsafe-eval' is ever needed.
import { cpSync, mkdirSync, rmSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const src = join(root, 'node_modules', 'pdfjs-dist')
const out = join(root, 'public', 'pdfjs')

rmSync(out, { recursive: true, force: true })
mkdirSync(out, { recursive: true })
cpSync(join(src, 'build', 'pdf.worker.min.mjs'), join(out, 'pdf.worker.min.mjs'))
cpSync(join(src, 'cmaps'), join(out, 'cmaps'), { recursive: true })
cpSync(join(src, 'standard_fonts'), join(out, 'standard_fonts'), { recursive: true })
