import path from 'node:path'
import { test, expect, type Page } from '@playwright/test'
import { REPO_ROOT } from '../support/kavach'
import { demoVault, nextCode, unlock } from '../support/demo'

/**
 * README screenshots, from a demo vault (e2e/support/seed.ts) - never real data.
 * Regenerate after UI changes: `npm run screenshots` (needs `mvn -B package` first).
 */
const OUT = path.join(REPO_ROOT, 'docs', 'assets', 'screenshots')

async function shoot(page: Page, name: string) {
  // Let fonts, query refetches and dialog animations settle so the images are stable.
  await page.evaluate(() => document.fonts.ready)
  await page.waitForLoadState('networkidle')
  await page.waitForTimeout(400)
  // Clicking a control near the bottom (e.g. the theme toggle) scrolls its container; reset the
  // page behind any dialog to the top so every image starts at the header.
  await page.evaluate(() => {
    for (const el of [document.scrollingElement, ...document.querySelectorAll('*')]) {
      if (el && el.scrollTop > 0 && !el.closest('[role="dialog"]')) el.scrollTop = 0
    }
  })
  await page.screenshot({ path: path.join(OUT, `${name}.png`) })
}

test('README screenshots', async ({ page }) => {
  const vault = demoVault()

  await test.step('lock screen', async () => {
    await page.goto(vault.baseURL)
    await expect(page.getByLabel('Master password')).toBeVisible()
    await shoot(page, 'lock-screen')
  })

  await test.step('dashboard (dark)', async () => {
    await unlock(page, vault)
    await expect(page.getByText('Northwind Bank').first()).toBeVisible()
    await shoot(page, 'dashboard-dark')
  })

  await test.step('password reveal', async () => {
    await page.getByRole('button', { name: 'Reveal Gmail with authenticator code' }).click()
    await page.getByLabel('Authenticator code', { exact: true }).fill(await nextCode(vault))
    await page.getByRole('button', { name: 'Verify' }).click()
    // The password arrives masked, with Show / Copy buttons: that is what the screenshot shows.
    await expect(page.getByRole('button', { name: 'Copy password' })).toBeVisible()
    await shoot(page, 'password-reveal')
    await page.keyboard.press('Escape')
    await expect(page.getByRole('dialog')).toHaveCount(0)
  })

  await test.step('documents', async () => {
    await page.getByRole('link', { name: /^Documents( \d+)?$/ }).click()
    await expect(page.getByText('Lease agreement 2027')).toBeVisible()
    await shoot(page, 'documents')
  })

  await test.step('document viewer', async () => {
    await page.getByRole('button', { name: 'Open Lease agreement 2027 with authenticator code' }).click()
    await page.getByLabel('Authenticator code', { exact: true }).fill(await nextCode(vault))
    await page.getByRole('button', { name: 'Open', exact: true }).click()
    await expect(page.locator('canvas').first()).toBeVisible({ timeout: 20_000 })
    await shoot(page, 'document-viewer')
    await page.keyboard.press('Escape')
    await expect(page.getByRole('dialog')).toHaveCount(0)
  })

  await test.step('health', async () => {
    await page.getByRole('link', { name: /^Health( \d+)?$/ }).click()
    await expect(page.getByText('Netflix').first()).toBeVisible()
    await shoot(page, 'health')
  })

  await test.step('dashboard (light)', async () => {
    await page.getByRole('link', { name: /^Vault( \d+)?$/ }).click()
    await page.getByRole('button', { name: 'Switch to light mode' }).click()
    await expect(page.locator('html')).not.toHaveClass(/dark/)
    await shoot(page, 'dashboard-light')
  })
})
