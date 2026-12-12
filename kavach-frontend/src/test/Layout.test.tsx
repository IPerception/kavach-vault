import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { Layout } from '../components/Layout'
import { useKavachStore } from '../store/useKavachStore'
import { listCredentials, getHealthReport } from '../api/credentials'
import { listDocuments } from '../api/documents'
import type { CredentialHealth, CredentialSummary } from '../api/types'

vi.stubGlobal('__APP_VERSION__', '9.9.9')

vi.mock('../api/credentials', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/credentials')>()),
  listCredentials: vi.fn(),
  getHealthReport: vi.fn(),
}))

vi.mock('../api/documents', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/documents')>()),
  listDocuments: vi.fn(),
}))

const daysAgo = (n: number) => new Date(Date.now() - n * 86_400_000).toISOString()

function cred(id: number, over: Partial<CredentialSummary> = {}): CredentialSummary {
  return {
    id,
    purpose: `item ${id}`,
    credentialType: 'PASSWORD',
    createdAt: daysAgo(10),
    updatedAt: daysAgo(1),
    ...over,
  }
}

function health(id: number, strengthScore: CredentialHealth['strengthScore']): CredentialHealth {
  return { id, purpose: `item ${id}`, strengthScore, strengthLabel: 'x', duplicate: false, updatedAt: daysAgo(1) }
}

// Link text is a label span plus a count span; jsdom has no CSS, so no space between them.
const withCount = (label: string, count: number) => new RegExp(`^${label}\\s*${count}$`)

function renderLayout(path = '/dashboard', status?: { vaultId?: string; profile?: string | null }) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  if (status) client.setQueryData(['vault-status'], { initialized: true, ...status })
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="dashboard" element={<p>dashboard screen</p>} />
            <Route path="health" element={<p>health screen</p>} />
            <Route path="audit" element={<p>audit screen</p>} />
            <Route path="settings" element={<input aria-label="a settings field" />} />
          </Route>
          <Route path="add" element={<p>add screen</p>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('Layout', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    useKavachStore.setState({ status: 'unlocked', colorMode: 'dark', doLogout: vi.fn() })
    vi.mocked(listCredentials).mockResolvedValue([
      cred(1, { tags: ['work'] }), // weak
      cred(2, { tags: ['work', 'bank'], updatedAt: daysAgo(100) }), // stale
      cred(3), // healthy
      cred(4, { credentialType: 'NOTE', updatedAt: daysAgo(500) }), // note: ignored
    ])
    vi.mocked(getHealthReport).mockResolvedValue([health(1, 1), health(2, 4), health(3, 4)])
    const doc = (id: number) => ({
      id, title: `doc ${id}`, mimeType: 'application/pdf', sizeBytes: 1, createdAt: daysAgo(1),
      updatedAt: daysAgo(1), fileMissing: false, unreadable: false,
    })
    vi.mocked(listDocuments).mockResolvedValue([doc(1), doc(2), doc(3)])
  })

  it('shows the number of documents next to Documents', async () => {
    renderLayout()
    expect(await screen.findByRole('link', { name: withCount('Documents', 3) })).toBeInTheDocument()
  })

  it('renders the sidebar nav with the current page marked', async () => {
    renderLayout('/audit')
    const nav = screen.getByRole('navigation', { name: 'Vault sections' })

    expect(within(nav).getByRole('link', { name: 'Audit log' })).toHaveAttribute('aria-current', 'page')
    expect(within(nav).getByRole('link', { name: /^Vault/ })).not.toHaveAttribute('aria-current')
    expect(within(nav).getByRole('link', { name: /^Health/ })).toHaveAttribute('href', '/health')
    expect(within(nav).getByRole('link', { name: 'Settings' })).toHaveAttribute('href', '/settings')
    expect(await screen.findByText('audit screen')).toBeInTheDocument()
  })

  it('shows the Health count as weak + stale passwords, each once, notes excluded', async () => {
    renderLayout()
    expect(await screen.findByRole('link', { name: withCount('Health', 2) })).toBeInTheDocument()
  })

  it('shows the Health count in fair only when something needs attention, muted at 0', async () => {
    const { unmount } = renderLayout()
    const busy = await screen.findByRole('link', { name: withCount('Health', 2) })
    expect(within(busy).getByText('2')).toHaveClass('text-fair-text')
    unmount()

    vi.mocked(listCredentials).mockResolvedValue([cred(1), cred(2)])
    vi.mocked(getHealthReport).mockResolvedValue([health(1, 4), health(2, 4)])
    renderLayout()
    const calm = await screen.findByRole('link', { name: withCount('Health', 0) })
    const count = within(calm).getByText('0')
    expect(count).toHaveClass('text-muted')
    expect(count).not.toHaveClass('text-fair-text')
  })

  it('still counts stale passwords when the health report fails', async () => {
    vi.mocked(getHealthReport).mockRejectedValue(new Error('no session key'))
    renderLayout()
    expect(await screen.findByRole('link', { name: withCount('Vault', 4) })).toBeInTheDocument()
    expect(await screen.findByRole('link', { name: withCount('Health', 1) })).toBeInTheDocument()
  })

  it('lists tags with counts as links into the dashboard filter', async () => {
    renderLayout()
    const work = await screen.findByRole('link', { name: withCount('#work', 2) })
    expect(work).toHaveAttribute('href', '/dashboard?tag=work')
    expect(screen.getByRole('link', { name: withCount('#bank', 1) })).toHaveAttribute('href', '/dashboard?tag=bank')
  })

  it('marks the tag in the URL as current', async () => {
    renderLayout('/dashboard?tag=bank')
    expect(await screen.findByRole('link', { name: withCount('#bank', 1) })).toHaveAttribute('aria-current', 'true')
    expect(screen.getByRole('link', { name: withCount('#work', 2) })).not.toHaveAttribute('aria-current')
  })

  it('Lock ends the session through doLogout', async () => {
    const doLogout = vi.fn()
    useKavachStore.setState({ doLogout })
    renderLayout()

    await userEvent.click(screen.getByRole('button', { name: 'Lock' }))

    expect(doLogout).toHaveBeenCalledTimes(1)
    expect(screen.queryByRole('button', { name: /sign out/i })).not.toBeInTheDocument()
  })

  it('the mode toggle flips colorMode', async () => {
    renderLayout()

    await userEvent.click(screen.getByRole('button', { name: 'Switch to light mode' }))
    expect(useKavachStore.getState().colorMode).toBe('light')

    await userEvent.click(screen.getByRole('button', { name: 'Switch to dark mode' }))
    expect(useKavachStore.getState().colorMode).toBe('dark')
  })

  it('the sidebar New item button opens /add', async () => {
    renderLayout()
    await userEvent.click(screen.getByRole('button', { name: 'New item' }))
    expect(await screen.findByText('add screen')).toBeInTheDocument()
  })

  it('N opens /add from any screen', async () => {
    renderLayout('/audit')
    await userEvent.keyboard('n')
    expect(await screen.findByText('add screen')).toBeInTheDocument()
  })

  it('N typed in a field does not open New item', async () => {
    renderLayout('/settings')
    await userEvent.type(screen.getByRole('textbox', { name: 'a settings field' }), 'n')
    expect(screen.queryByText('add screen')).not.toBeInTheDocument()
  })

  it('N does nothing while a dialog is open', async () => {
    renderLayout('/audit')
    const open = document.createElement('div')
    open.setAttribute('role', 'dialog')
    document.body.appendChild(open)
    await userEvent.keyboard('n')
    expect(screen.queryByText('add screen')).not.toBeInTheDocument()
    open.remove()
  })

  it('shows the status bar with the real origin and version', async () => {
    renderLayout()
    const footer = screen.getByRole('contentinfo')

    expect(within(footer).getByText('unlocked')).toBeInTheDocument()
    expect(within(footer).getByText('AES-256-GCM')).toBeInTheDocument()
    expect(within(footer).getByText('v9.9.9')).toBeInTheDocument()
    expect(within(footer).getByText(window.location.origin)).toBeInTheDocument()
    expect(within(footer).getByText('local only')).toBeInTheDocument()
    expect(await within(footer).findByText('4 items')).toBeInTheDocument()
  })

  it('shows the expiry banner on other screens but not on the dashboard', async () => {
    const { unmount } = renderLayout('/audit')
    expect(await screen.findByRole('link', { name: 'Review in Health' })).toBeInTheDocument()
    unmount()

    renderLayout('/dashboard')
    await screen.findByRole('link', { name: withCount('Health', 2) })
    expect(screen.queryByRole('link', { name: 'Review in Health' })).not.toBeInTheDocument()
  })

  it('shows the profile in the status bar when there is one', async () => {
    renderLayout('/dashboard', { vaultId: 'v1', profile: 'Anita' })
    expect(await screen.findByText('profile: Anita')).toBeInTheDocument()
  })

  it('shows no profile in the status bar without one', async () => {
    renderLayout('/dashboard', { vaultId: 'v1', profile: null })
    await screen.findByRole('link', { name: withCount('Documents', 3) })
    expect(screen.queryByText(/^profile:/)).not.toBeInTheDocument()
  })

  it('applies the expiry period of the current vault only', async () => {
    // item 2 is 100 days old: stale under the 90-day default, fine under 180.
    localStorage.setItem('kavach_expiry_days:vault-a', '180')
    const { unmount } = renderLayout('/dashboard', { vaultId: 'vault-a' })
    expect(await screen.findByRole('link', { name: withCount('Health', 1) })).toBeInTheDocument()
    unmount()
    renderLayout('/dashboard', { vaultId: 'vault-b' })
    expect(await screen.findByRole('link', { name: withCount('Health', 2) })).toBeInTheDocument()
  })
})
