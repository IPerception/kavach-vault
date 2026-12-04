import { createHmac } from 'node:crypto'

// RFC 6238 TOTP (SHA-1, 6 digits, 30 s) - what authenticator apps and the samstevens library use.
const PERIOD_SECONDS = 30

function base32Decode(input: string): Buffer {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
  const clean = input.replace(/=+$/, '').replace(/\s/g, '').toUpperCase()
  let bits = 0
  let value = 0
  const out: number[] = []
  for (const ch of clean) {
    const idx = alphabet.indexOf(ch)
    if (idx < 0) throw new Error(`Not base32: ${ch}`)
    value = (value << 5) | idx
    bits += 5
    if (bits >= 8) {
      out.push((value >>> (bits - 8)) & 0xff)
      bits -= 8
    }
  }
  return Buffer.from(out)
}

export function timeStep(nowMs: number = Date.now()): number {
  return Math.floor(nowMs / 1000 / PERIOD_SECONDS)
}

export function codeForStep(secret: string, step: number): string {
  const counter = Buffer.alloc(8)
  counter.writeBigUInt64BE(BigInt(step))
  const hmac = createHmac('sha1', base32Decode(secret)).update(counter).digest()
  const offset = hmac[hmac.length - 1] & 0x0f
  const binary = (hmac.readUInt32BE(offset) & 0x7fffffff) % 1_000_000
  return binary.toString().padStart(6, '0')
}

/**
 * Kavach accepts each time step once per user, so a second code needs a newer step.
 * Waits (up to ~30 s) until the step is after `lastUsedStep`, then returns its code.
 */
export async function freshCode(secret: string, lastUsedStep: number): Promise<{ code: string; step: number }> {
  let step = timeStep()
  while (step <= lastUsedStep) {
    const msIntoStep = Date.now() % (PERIOD_SECONDS * 1000)
    await new Promise((r) => setTimeout(r, PERIOD_SECONDS * 1000 - msIntoStep + 250))
    step = timeStep()
  }
  return { code: codeForStep(secret, step), step }
}
