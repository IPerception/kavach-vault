import { spawn, type ChildProcess } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { request } from '@playwright/test'

/** Repository root, from kavach-frontend/e2e/support. */
export const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', '..')
const JAR = path.join(REPO_ROOT, 'kavach-backend', 'target', 'kavach.jar')

export interface RunningKavach {
  baseURL: string
  dataDir: string
  stop: () => Promise<void>
}

/**
 * A throwaway data folder under the OS temp dir. Never the real ~/.kavach: the folder holds the
 * vault, its TLS certificate and the port file, and is wiped before each run.
 */
export function throwawayDataDir(name: string): string {
  const dir = path.join(tmpdir(), `kavach-e2e-${name}`)
  rmSync(dir, { recursive: true, force: true })
  mkdirSync(dir, { recursive: true })
  return dir
}

function javaExecutable(): string {
  const home = process.env.KAVACH_JAVA_HOME ?? process.env.JAVA_HOME
  return home ? path.join(home, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java'
}

/** Polls `probe` until it returns a value; an error thrown by `probe` ends the wait at once. */
async function waitFor<T>(what: string, timeoutMs: number, probe: () => Promise<T | undefined>): Promise<T> {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const value = await probe()
    if (value !== undefined) return value
    await new Promise((r) => setTimeout(r, 250))
  }
  throw new Error(`Timed out waiting for ${what}`)
}

/**
 * Starts the packaged jar (build it first: `mvn -B package` from the repo root) on `dataDir`.
 * PortSelector picks 8080/8090/8100 or a free port and writes the URL to kavach.port in the
 * data directory, so the URL is read from <dataDir>/kavach.port (-Dkavach.open-browser=false
 * keeps the app from opening a browser or tray icon during tests).
 */
export async function startKavach(dataDir: string): Promise<RunningKavach> {
  if (!existsSync(JAR)) {
    throw new Error(`${JAR} not found. Build it first: mvn -B package (from the repo root).`)
  }
  const child: ChildProcess = spawn(javaExecutable(), [`-Dkavach.data.dir=${dataDir}`, '-Dkavach.open-browser=false', '-jar', JAR], {
    cwd: dataDir,
    stdio: ['ignore', 'ignore', 'pipe'],
  })
  let stderr = ''
  child.stderr?.on('data', (d) => { stderr = (stderr + String(d)).slice(-4000) })
  const exited = new Promise<void>((resolve) => child.once('exit', () => resolve()))

  const stop = async () => {
    if (child.exitCode === null) {
      child.kill()
      await exited
    }
  }

  try {
    const portFile = path.join(dataDir, 'kavach.port')
    const baseURL = await waitFor('kavach.port', 60_000, async () => {
      if (child.exitCode !== null) throw new Error(`Kavach exited early:\n${stderr}`)
      return existsSync(portFile) ? readFileSync(portFile, 'utf8').trim() : undefined
    })
    // The certificate is self-signed and per data folder: skip its check for this request only.
    const api = await request.newContext({ baseURL, ignoreHTTPSErrors: true })
    try {
      await waitFor('the API', 60_000, async () => {
        if (child.exitCode !== null) throw new Error(`Kavach exited early:\n${stderr}`)
        const res = await api.get('/api/auth/status').catch(() => undefined)
        return res?.ok() ? true : undefined
      })
    } finally {
      await api.dispose()
    }
    return { baseURL, dataDir, stop }
  } catch (err) {
    await stop()
    throw err
  }
}
