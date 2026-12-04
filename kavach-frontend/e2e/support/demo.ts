import { expect, type Page } from '@playwright/test'
import type { DemoVault } from './seed'
import { freshCode } from './totp'

export function demoVault(): DemoVault {
  const raw = process.env.KAVACH_DEMO
  if (!raw) throw new Error('KAVACH_DEMO is not set: run through playwright.config.ts (global setup).')
  return JSON.parse(raw) as DemoVault
}

/** Logs in through the lock screen and waits for the dashboard. */
export async function unlock(page: Page, vault: DemoVault): Promise<void> {
  await page.goto(vault.baseURL)
  await page.getByLabel('Username').fill(vault.username)
  await page.getByLabel('Master password').fill(vault.password)
  await page.getByRole('button', { name: 'Unlock' }).click()
  await expect(page).toHaveURL(/\/dashboard/)
}

/**
 * The next usable authenticator code. Kavach takes each 30 s step once per user, so this may
 * wait for the next step; `vault.lastUsedStep` is advanced in place.
 */
export async function nextCode(vault: DemoVault): Promise<string> {
  const { code, step } = await freshCode(vault.totpSecret, vault.lastUsedStep)
  vault.lastUsedStep = step
  return code
}
