import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router-dom'
import { LockScreen } from '../screens/LockScreen'
import { login } from '../api/auth'
import { useKavachStore } from '../store/useKavachStore'

vi.mock('../api/auth', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/auth')>()),
  login: vi.fn(),
}))

const VAULT = 'a1b2c3d4e5f60718293a4b5c6d7e8f90'

function renderLock(vaultId: string | undefined = VAULT, profile?: string | null) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  // App loads the status before showing the lock screen; seed the same cache entry.
  client.setQueryData(['vault-status'], { initialized: true, vaultId, profile })
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <LockScreen />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('LockScreen', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    useKavachStore.setState({ status: 'locked', colorMode: 'dark' })
  })

  it('shows the gold banner, the locked badge and the trust footer', () => {
    renderLock()
    expect(screen.getByRole('img', { name: /Kavach/ })).toHaveAttribute('src', '/kavach-banner.webp')
    expect(screen.getByRole('heading', { name: 'Unlock vault' })).toBeInTheDocument()
    expect(screen.getByText('locked')).toBeInTheDocument()
    expect(screen.getByText('v0.0.0-test')).toBeInTheDocument()
    expect(screen.getByText('PBKDF2 600k + AES-256-GCM')).toBeInTheDocument()
    expect(screen.getByText('local only')).toBeInTheDocument()
    expect(document.querySelector('img[src*="Kavach-Logo"]')).toBeNull()
  })

  it('shows the profile chip when the vault has a profile', () => {
    renderLock(VAULT, 'Anita')
    expect(screen.getByTestId('profile-chip')).toHaveTextContent('Anita')
  })

  it('shows no profile chip without a profile', () => {
    renderLock(VAULT, null)
    expect(screen.queryByTestId('profile-chip')).not.toBeInTheDocument()
    renderLock(VAULT, undefined)
    expect(screen.queryByTestId('profile-chip')).not.toBeInTheDocument()
  })

  it('tells another person how to open their own profile, only when there is a profile', () => {
    renderLock(VAULT, null)
    expect(screen.queryByTestId('other-profile-hint')).not.toBeInTheDocument()
    renderLock(VAULT, 'Anita')
    expect(screen.getByTestId('other-profile-hint')).toHaveTextContent(
      'Not Anita? Choose Switch profile... from the Kavach tray icon, or start Kavach again.',
    )
  })

  it('asks for the username only when none is stored', () => {
    renderLock()
    expect(screen.getByLabelText('Username')).toBeInTheDocument()
  })

  it('greets a stored user and hides the username field', () => {
    localStorage.setItem(`kavach_username:${VAULT}`, 'prashu')
    renderLock()
    expect(screen.queryByLabelText('Username')).not.toBeInTheDocument()
    expect(screen.getByText('prashu')).toBeInTheDocument()
  })

  it('shows "Incorrect password" when login fails', async () => {
    localStorage.setItem(`kavach_username:${VAULT}`, 'prashu')
    vi.mocked(login).mockRejectedValue(new Error('401'))
    renderLock()
    await userEvent.type(screen.getByLabelText('Master password'), 'wrong')
    await userEvent.click(screen.getByRole('button', { name: 'Unlock' }))
    expect(await screen.findByText('Incorrect password')).toBeInTheDocument()
    expect(useKavachStore.getState().status).toBe('locked')
  })

  it('unlocks with the right password (Enter submits)', async () => {
    localStorage.setItem(`kavach_username:${VAULT}`, 'prashu')
    vi.mocked(login).mockResolvedValue({} as never)
    renderLock()
    await userEvent.type(screen.getByLabelText('Master password'), 'right{Enter}')
    await waitFor(() => expect(useKavachStore.getState().status).toBe('unlocked'))
    expect(vi.mocked(login).mock.calls[0][0]).toEqual({ username: 'prashu', password: 'right' })
  })

  it('remembers the username after a successful unlock', async () => {
    vi.mocked(login).mockResolvedValue({} as never)
    renderLock()
    await userEvent.type(screen.getByLabelText('Username'), 'prashu')
    await userEvent.type(screen.getByLabelText('Master password'), 'right{Enter}')
    await waitFor(() => expect(useKavachStore.getState().status).toBe('unlocked'))
    expect(localStorage.getItem(`kavach_username:${VAULT}`)).toBe('prashu')
  })

  it('does not remember a username when the unlock fails', async () => {
    vi.mocked(login).mockRejectedValue(new Error('401'))
    renderLock()
    await userEvent.type(screen.getByLabelText('Username'), 'someone')
    await userEvent.type(screen.getByLabelText('Master password'), 'wrong{Enter}')
    expect(await screen.findByText('Incorrect password')).toBeInTheDocument()
    expect(localStorage.getItem(`kavach_username:${VAULT}`)).toBeNull()
  })

  it('does not greet a user remembered for a different vault', () => {
    // e.g. a test data dir and the real vault both served from https://localhost:8080
    localStorage.setItem('kavach_username:ffffffffffffffffffffffffffffffff', 'someone-else')
    renderLock()
    expect(screen.getByLabelText('Username')).toBeInTheDocument()
    expect(screen.queryByText('someone-else')).not.toBeInTheDocument()
  })

  it('ignores the old global key and removes it after an unlock', async () => {
    localStorage.setItem('kavach_username', 'stale-name')
    vi.mocked(login).mockResolvedValue({} as never)
    renderLock()
    expect(screen.getByLabelText('Username')).toBeInTheDocument()
    await userEvent.type(screen.getByLabelText('Username'), 'prashu')
    await userEvent.type(screen.getByLabelText('Master password'), 'right{Enter}')
    await waitFor(() => expect(useKavachStore.getState().status).toBe('unlocked'))
    expect(localStorage.getItem('kavach_username')).toBeNull()
    expect(localStorage.getItem(`kavach_username:${VAULT}`)).toBe('prashu')
  })

  it('switches colour mode from the corner toggle', async () => {
    renderLock()
    await userEvent.click(screen.getByRole('button', { name: 'Switch to light mode' }))
    expect(useKavachStore.getState().colorMode).toBe('light')
  })
})
