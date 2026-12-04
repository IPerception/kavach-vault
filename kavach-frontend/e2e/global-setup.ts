import type { FullConfig } from '@playwright/test'
import { startKavach, throwawayDataDir } from './support/kavach'
import { seedDemoVault } from './support/seed'

/**
 * Starts Kavach on a fresh throwaway vault, fills it with demo data, and hands the login details
 * to the tests through KAVACH_DEMO (workers inherit the environment). Returns the teardown.
 */
export default async function globalSetup(_config: FullConfig) {
  const kavach = await startKavach(throwawayDataDir('demo'))
  try {
    const vault = await seedDemoVault(kavach.baseURL)
    process.env.KAVACH_DEMO = JSON.stringify(vault)
  } catch (err) {
    await kavach.stop()
    throw err
  }
  return () => kavach.stop()
}
