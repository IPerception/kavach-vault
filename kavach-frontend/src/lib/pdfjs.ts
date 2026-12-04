import type { PDFDocumentProxy } from 'pdfjs-dist'

// pdf.js is loaded on first use, so the main bundle does not carry it.
//
// CSP (SecurityHeadersFilter): scripts and workers are 'self' only, and there is no
// unsafe-eval and no wasm-unsafe-eval. So:
//  - the worker is a same-origin file (/pdfjs/pdf.worker.min.mjs, copied by
//    scripts/copy-pdfjs-assets.mjs); default-src 'self' covers it, no blob: worker;
//  - no eval: pdf.js 6 has no isEvalSupported option any more because it never uses
//    eval/new Function (checked in build/pdf.mjs and build/pdf.worker.mjs);
//  - useWasm:false          JPX/ICC/etc. use the JS decoders instead of WebAssembly;
//  - disableFontFace:true   glyphs are drawn as canvas paths, no FontFace/data: font loading;
//  - cMaps and standard fonts are fetched from the same origin (connect-src 'self').
// Pages are painted on a canvas only; no text or annotation layers (so no PDF scripts, no
// links, no form widgets).
const BASE = '/pdfjs/'

export type PdfjsModule = typeof import('pdfjs-dist')

let loading: Promise<PdfjsModule> | null = null

export function loadPdfjs(): Promise<PdfjsModule> {
  loading ??= import('pdfjs-dist').then((pdfjs) => {
    pdfjs.GlobalWorkerOptions.workerSrc = `${BASE}pdf.worker.min.mjs`
    return pdfjs
  })
  return loading
}

/** Opens a PDF from decrypted bytes. The caller must destroy its loadingTask when done. */
export async function openPdf(data: ArrayBuffer): Promise<PDFDocumentProxy> {
  const pdfjs = await loadPdfjs()
  const task = pdfjs.getDocument({
    data: new Uint8Array(data),
    useWasm: false,
    disableFontFace: true,
    enableXfa: false,
    cMapUrl: `${BASE}cmaps/`,
    cMapPacked: true,
    standardFontDataUrl: `${BASE}standard_fonts/`,
  })
  return task.promise
}
