import { defineConfig } from '@playwright/test'

/**
 * Browser runs against the packaged app (kavach-backend/target/kavach.jar, built by
 * `mvn -B package`), started by e2e/global-setup.ts on a throwaway vault filled with demo data.
 * Not part of the Maven build or CI yet.
 *
 *   npm run screenshots   regenerate docs/assets/screenshots/*.png for the README
 */
export default defineConfig({
  testDir: 'e2e',
  globalSetup: './e2e/global-setup.ts',
  // One vault and single-use TOTP codes: run tests one at a time.
  workers: 1,
  fullyParallel: false,
  timeout: 120_000,
  reporter: 'list',
  use: {
    browserName: 'chromium',
    ignoreHTTPSErrors: true,
    viewport: { width: 1280, height: 800 },
    deviceScaleFactor: 1,
    colorScheme: 'dark',
  },
  projects: [
    { name: 'screenshots', testMatch: /.*\.shots\.ts/ },
  ],
})
