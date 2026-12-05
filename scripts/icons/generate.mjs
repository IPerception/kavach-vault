// Generates the committed icon/image assets. Run: npm ci && node generate.mjs
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import sharp from 'sharp'
import pngToIco from 'png-to-ico'

const here = path.dirname(fileURLToPath(import.meta.url))
const root = path.resolve(here, '..', '..')
const packaging = path.join(root, 'kavach-backend', 'src', 'main', 'packaging')
const publicDir = path.join(root, 'kavach-frontend', 'public')
const svg = (name) => fs.readFileSync(path.join(here, name))

fs.mkdirSync(packaging, { recursive: true })

const render = (input, px) => sharp(input, { density: 384 }).resize(px, px).png().toBuffer()

// Small sizes use the simplified marks; larger ones use the app icon tile.
const markFor = (px) => (px <= 16 ? svg('mark-16.svg') : px <= 24 ? svg('mark-24.svg') : null)
const icoSizes = [16, 24, 32, 48, 64, 128, 256]
const icoPngs = []
for (const px of icoSizes) {
  const small = markFor(px)
  icoPngs.push(await render(small ?? svg('app-icon.svg'), px))
}
fs.writeFileSync(path.join(packaging, 'kavach.ico'), await pngToIco(icoPngs))
fs.writeFileSync(path.join(packaging, 'kavach.png'), await render(svg('app-icon.svg'), 256))

// Favicon fallback: the 32 px mark, no tile.
fs.writeFileSync(path.join(publicDir, 'favicon-32.png'), await render(svg('mark-32.svg'), 32))

// Lock screen and setup wizard hero: the gold shield banner, cropped to 2:1 (trims empty
// space above and below) at 2x the 560 px lock card width.
await sharp(path.join(here, 'kavach-banner.png'))
  .resize(1120, 560, { fit: 'cover' })
  .webp({ quality: 80, effort: 6 })
  .toFile(path.join(publicDir, 'kavach-banner.webp'))

// The system tray icon (kavach-backend/src/main/resources/tray-icon.png) is the 32 px favicon.
fs.copyFileSync(path.join(publicDir, 'favicon-32.png'),
  path.join(root, 'kavach-backend', 'src', 'main', 'resources', 'tray-icon.png'))

// The GitHub Pages site (docs/index.html) uses the same banner and favicons.
const siteBrand = path.join(root, 'docs', 'assets', 'brand')
fs.mkdirSync(siteBrand, { recursive: true })
for (const name of ['kavach-banner.webp', 'favicon-32.png']) {
  fs.copyFileSync(path.join(publicDir, name), path.join(siteBrand, name))
}
fs.copyFileSync(path.join(here, 'mark-32.svg'), path.join(siteBrand, 'favicon.svg'))

console.log('icons generated')
