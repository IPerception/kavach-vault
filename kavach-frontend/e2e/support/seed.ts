import { chromium, request, expect } from '@playwright/test'
import { codeForStep, timeStep } from './totp'

/** Everything later steps need to log in and pass a TOTP prompt. Demo data only. */
export interface DemoVault {
  baseURL: string
  username: string
  password: string
  totpSecret: string
  /** The time step the setup code used; the next code must come from a later step. */
  lastUsedStep: number
}

const USERNAME = 'alex'
const PASSWORD = 'Demo-Vault-Passw0rd!'

// Made-up accounts. The two weak passwords are deliberate, so Health has findings.
const CREDENTIALS = [
  { purpose: 'Gmail', username: 'alex.demo@example.com', password: 'vH3#qL9!zR2@wT6m', url: 'https://mail.google.com', tags: ['personal', 'email'], favourite: true },
  { purpose: 'GitHub', username: 'alex-demo', password: 'G1t#Hub-9xQ2!mPv', url: 'https://github.com', tags: ['work', 'dev'], favourite: true },
  { purpose: 'Northwind Bank', username: '40021987', password: 'Nw!8rT#4kZ6qY2@p', url: 'https://bank.example.com', tags: ['finance'], favourite: true },
  { purpose: 'AWS Console', username: 'alex@demo-co.example', password: 'Aw5$Cn9!xL3#tR7v', url: 'https://console.aws.amazon.com', tags: ['work', 'dev'] },
  { purpose: 'Netflix', username: 'alex.demo@example.com', password: 'letmein', url: 'https://www.netflix.com', tags: ['personal', 'streaming'] },
  { purpose: 'Spotify', username: 'alex.demo@example.com', password: 'password', url: 'https://open.spotify.com', tags: ['personal', 'streaming'] },
  { purpose: 'Home router', username: 'admin', password: 'R0uter!Adm1n-2026', url: 'http://192.168.1.1', tags: ['home'] },
  { purpose: 'Electricity provider', username: 'alex.demo', password: 'Pw3r#Grid8!kQ1z', url: 'https://energy.example.com', tags: ['home', 'finance'] },
]

const NOTES = [
  { title: 'Wi-Fi guest network', body: 'SSID: Demo-Guest\nPassword: correct-horse-battery', tags: ['home'] },
  { title: 'Passport details', body: 'Number: X0000000 (sample)\nExpires: 2031-05-14', tags: ['travel'] },
]

/** A one-page sample PDF and a sample image, rendered by Chromium so they look like real files. */
async function sampleFiles(): Promise<{ pdf: Buffer; png: Buffer }> {
  const browser = await chromium.launch()
  try {
    const page = await browser.newPage()
    await page.setContent(`
      <body style="font-family: Georgia, serif; margin: 64px; color: #222">
        <p style="font: 12px sans-serif; color: #999; letter-spacing: .1em">SAMPLE DOCUMENT - DEMO DATA</p>
        <h1 style="margin-top: 8px">Residential Lease Agreement</h1>
        <p>This agreement is made between <b>Northwind Properties</b> ("Landlord") and
        <b>Alex Demo</b> ("Tenant") for the premises at 42 Example Street, Sample City.</p>
        <h3>1. Term</h3><p>The lease begins on 1 January 2027 and ends on 31 December 2027.</p>
        <h3>2. Rent</h3><p>Monthly rent is payable on the first day of each month.</p>
        <h3>3. Deposit</h3><p>A security deposit equal to one month's rent is held by the Landlord.</p>
        <p style="margin-top: 48px">Signed: ____________________ &nbsp;&nbsp; Date: __________</p>
      </body>`)
    const pdf = await page.pdf({ format: 'A4' })

    await page.setViewportSize({ width: 900, height: 560 })
    await page.setContent(`
      <body style="margin:0; display:grid; place-items:center; height:100vh; background:#e9edf2">
        <div style="width:760px; height:440px; border-radius:24px; padding:36px; box-sizing:border-box;
             background:linear-gradient(135deg,#1f3a5f,#3d6a9e); color:#fff; font-family:sans-serif">
          <div style="font-size:14px; letter-spacing:.2em; opacity:.8">SAMPLE - NOT A REAL DOCUMENT</div>
          <div style="font-size:34px; font-weight:700; margin-top:10px">Health Insurance Card</div>
          <div style="margin-top:60px; font-size:16px; opacity:.8">Member</div>
          <div style="font-size:28px">Alex Demo</div>
          <div style="margin-top:24px; font-size:16px; opacity:.8">Member ID</div>
          <div style="font-size:28px; font-family:monospace">DEMO-0000-1234</div>
        </div>
      </body>`)
    const png = await page.screenshot()
    return { pdf, png }
  } finally {
    await browser.close()
  }
}

/** Creates the demo user, enrols TOTP and fills the vault, all through the public API. */
export async function seedDemoVault(baseURL: string): Promise<DemoVault> {
  const api = await request.newContext({ baseURL, ignoreHTTPSErrors: true })
  try {
    const ok = async (res: Awaited<ReturnType<typeof api.post>>, what: string) => {
      expect(res.ok(), `${what}: ${res.status()} ${await res.text()}`).toBeTruthy()
      return res
    }
    await ok(await api.post('/api/auth/register', {
      data: { username: USERNAME, email: 'alex.demo@example.com', password: PASSWORD },
    }), 'register')
    await ok(await api.post('/api/auth/login', { data: { username: USERNAME, password: PASSWORD } }), 'login')

    const setup = (await (await ok(await api.post('/api/auth/totp/setup'), 'totp setup')).json()) as { secret: string }
    const step = timeStep()
    await ok(await api.post('/api/auth/totp/confirm', { data: { code: codeForStep(setup.secret, step) } }), 'totp confirm')

    for (const { favourite, ...cred } of CREDENTIALS) {
      const created = (await (await ok(await api.post('/api/credentials', { data: cred }), cred.purpose)).json()) as { id: number }
      if (favourite) await ok(await api.put(`/api/credentials/${created.id}/favourite`), `favourite ${cred.purpose}`)
    }
    for (const note of NOTES) {
      await ok(await api.post('/api/credentials/notes', { data: note }), note.title)
    }

    const { pdf, png } = await sampleFiles()
    const uploads = [
      { title: 'Lease agreement 2027', name: 'lease.pdf', mimeType: 'application/pdf', buffer: pdf },
      { title: 'Health insurance card', name: 'insurance-card.png', mimeType: 'image/png', buffer: png },
    ]
    for (const u of uploads) {
      await ok(await api.post('/api/documents', {
        multipart: { title: u.title, file: { name: u.name, mimeType: u.mimeType, buffer: u.buffer } },
      }), u.title)
    }

    // End the API session so the browser's own login starts clean.
    await api.post('/api/auth/logout')
    return { baseURL, username: USERNAME, password: PASSWORD, totpSecret: setup.secret, lastUsedStep: step }
  } finally {
    await api.dispose()
  }
}
