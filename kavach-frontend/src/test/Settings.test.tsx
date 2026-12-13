import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { Settings } from '../screens/Settings'
import { AxiosError, AxiosHeaders } from 'axios'
import { runBackupNow, getBackupDestination, setBackupDestination, clearBackupDestination } from '../api/backup'

vi.stubGlobal('__APP_VERSION__', '1.0.0')

vi.mock('../api/backup', () => ({
  getBackupDestination: vi.fn().mockResolvedValue({ destination: '' }),
  setBackupDestination: vi.fn(),
  clearBackupDestination: vi.fn(),
  runBackupNow: vi.fn(),
}))

function renderSettings(vaultId?: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  if (vaultId) client.setQueryData(['vault-status'], { initialized: true, vaultId })
  render(
    <QueryClientProvider client={client}>
      <Settings />
    </QueryClientProvider>,
  )
}

const DIALOGS = [
  { item: 'Change master password', title: 'Change master password' },
  { item: 'Authenticator app', title: 'Authenticator app' },
  { item: 'Export vault', title: 'Export vault' },
  { item: 'Import vault', title: 'Import vault' },
  { item: 'Backup destination', title: 'Backup destination' },
  { item: 'Password expiry', title: 'Password expiry' },
]

function serverError(status: number, detail: string) {
  const err = new AxiosError('Request failed', 'ERR_BAD_REQUEST')
  err.response = { status, statusText: '', headers: {}, config: { headers: new AxiosHeaders() }, data: { detail } }
  return err
}

async function openBackup() {
  await userEvent.click(screen.getByRole('button', { name: /Backup destination/ }))
  return screen.findByRole('dialog', { name: 'Backup destination' })
}

beforeEach(() => {
  vi.mocked(getBackupDestination).mockReset().mockResolvedValue({ destination: '' })
  vi.mocked(setBackupDestination).mockReset().mockResolvedValue({} as never)
  vi.mocked(clearBackupDestination).mockReset().mockResolvedValue({} as never)
  vi.mocked(runBackupNow).mockReset()
})

describe('Settings', () => {
  it.each(DIALOGS)('$item opens a dialog, shows no logo, and closes on Escape', async ({ item, title }) => {
    renderSettings()

    await userEvent.click(screen.getByRole('button', { name: new RegExp(item) }))

    const dialog = await screen.findByRole('dialog', { name: title })
    expect(dialog).toBeInTheDocument()
    expect(screen.queryByRole('img', { name: 'Kavach' })).not.toBeInTheDocument()
    expect(document.querySelector('img[src*="Kavach-Logo"]')).toBeNull()

    await userEvent.keyboard('{Escape}')
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  })

  it('reports documents copied by "Back up now"', async () => {
    vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\b' })
    vi.mocked(runBackupNow).mockResolvedValue({ path: 'D:\\b\\x.db', documentsCopied: 3, documentsMissing: 0 })
    renderSettings()
    await userEvent.click(screen.getByRole('button', { name: /Backup destination/ }))
    await userEvent.click(await screen.findByRole('button', { name: /back up now/i }))

    expect(await screen.findByText(/3 documents copied/)).toBeInTheDocument()
    expect(screen.queryByText(/missing from the vault/)).not.toBeInTheDocument()
  })

  it('warns when document files are missing and could not be backed up', async () => {
    vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\b' })
    vi.mocked(runBackupNow).mockResolvedValue({ path: 'D:\\b\\x.db', documentsCopied: 1, documentsMissing: 2 })
    renderSettings()
    await userEvent.click(screen.getByRole('button', { name: /Backup destination/ }))
    await userEvent.click(await screen.findByRole('button', { name: /back up now/i }))

    expect(await screen.findByText(/1 document copied/)).toBeInTheDocument()
    expect(await screen.findByText(/2 document files are missing from the vault/)).toBeInTheDocument()
  })

  describe('password expiry per vault', () => {
    beforeEach(() => localStorage.clear())

    it('shows each vault its own period', () => {
      localStorage.setItem('kavach_expiry_days:vault-a', '180')
      localStorage.setItem('kavach_expiry_days:vault-b', '60')
      renderSettings('vault-a')
      expect(screen.getByText('Remind when passwords are older than 180 days')).toBeInTheDocument()
    })

    it('falls back to the old unkeyed value until the vault saves its own', async () => {
      localStorage.setItem('kavach_expiry_days', '365')
      renderSettings('vault-a')
      expect(screen.getByText('Remind when passwords are older than 365 days')).toBeInTheDocument()

      await userEvent.click(screen.getByRole('button', { name: /Password expiry/ }))
      await userEvent.selectOptions(await screen.findByLabelText('Expiry period'), '60')
      await userEvent.click(screen.getByRole('button', { name: 'Save' }))

      expect(localStorage.getItem('kavach_expiry_days:vault-a')).toBe('60')
      expect(localStorage.getItem('kavach_expiry_days')).toBe('365') // other vaults still inherit it
      expect(await screen.findByText('Remind when passwords are older than 60 days')).toBeInTheDocument()
    })

    it('defaults to 90 days with nothing stored', () => {
      renderSettings('vault-a')
      expect(screen.getByText('Remind when passwords are older than 90 days')).toBeInTheDocument()
    })
  })

  describe('backup destination', () => {
    it('shows where backups really go when the folder differs from the destination', async () => {
      vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\Backups', folder: 'D:\\Backups\\Anita' })
      renderSettings()
      await openBackup()
      expect(screen.getByTestId('backup-current')).toHaveTextContent('Backups go to D:\\Backups\\Anita')
    })

    it('shows no extra line when the folder equals the destination', async () => {
      vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\Backups', folder: 'D:\\Backups' })
      renderSettings()
      await openBackup()
      expect(screen.getByTestId('backup-current')).not.toHaveTextContent('Backups go to')
    })

    it('shows the saved folder and the last backup time', async () => {
      vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\Backups', lastBackupAt: '2026-12-04T12:05:00' })
      renderSettings()
      await openBackup()

      const current = screen.getByTestId('backup-current')
      expect(current).toHaveTextContent('Backing up to D:\\Backups')
      expect(current).toHaveTextContent(/Last backup: .*2026/)
      expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled()
      expect(screen.queryByText('Unsaved change.')).not.toBeInTheDocument()
    })

    it('says backups are off when no folder is saved', async () => {
      renderSettings()
      await openBackup()

      expect(screen.getByTestId('backup-current')).toHaveTextContent('Automatic backups are off.')
      expect(screen.getByRole('button', { name: /back up now/i })).toBeDisabled()
      expect(screen.queryByRole('button', { name: /turn off backups/i })).not.toBeInTheDocument()
    })

    it('marks an edited path as unsaved and enables Save', async () => {
      vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\Backups' })
      renderSettings()
      await openBackup()

      await userEvent.type(screen.getByLabelText('Folder path'), '2')

      expect(screen.getByText('Unsaved change.')).toBeInTheDocument()
      expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled()
    })

    it('"Back up now" saves a typed path first, then backs up there', async () => {
      vi.mocked(getBackupDestination)
        .mockResolvedValueOnce({ destination: '' })
        .mockResolvedValue({ destination: 'C:\\K', lastBackupAt: '2026-12-04T12:05:00' })
      vi.mocked(runBackupNow).mockResolvedValue({ path: 'C:\\K\\x.db', documentsCopied: 0, documentsMissing: 0 })
      renderSettings()
      await openBackup()

      await userEvent.type(screen.getByLabelText('Folder path'), 'C:\\K')
      await userEvent.click(screen.getByRole('button', { name: /back up now/i }))

      expect(await screen.findByText(/Backup saved to: C:\\K\\x.db/)).toBeInTheDocument()
      expect(setBackupDestination).toHaveBeenCalledWith('C:\\K')
      expect(vi.mocked(setBackupDestination).mock.invocationCallOrder[0])
        .toBeLessThan(vi.mocked(runBackupNow).mock.invocationCallOrder[0])
      expect(screen.getByTestId('backup-current')).toHaveTextContent('Backing up to C:\\K')
    })

    it('does not back up when saving the typed path fails, and shows the server reason', async () => {
      vi.mocked(setBackupDestination).mockRejectedValue(
        serverError(400, 'Destination must be an existing directory: Z:\\nope'))
      renderSettings()
      await openBackup()

      await userEvent.type(screen.getByLabelText('Folder path'), 'Z:\\nope')
      await userEvent.click(screen.getByRole('button', { name: /back up now/i }))

      expect(await screen.findByText('Destination must be an existing directory: Z:\\nope')).toBeInTheDocument()
      expect(runBackupNow).not.toHaveBeenCalled()
    })

    it('shows the server reason when the backup itself fails', async () => {
      vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\b' })
      vi.mocked(runBackupNow).mockRejectedValue(serverError(400, 'No backup destination configured.'))
      renderSettings()
      await openBackup()

      await userEvent.click(screen.getByRole('button', { name: /back up now/i }))

      expect(await screen.findByText('No backup destination configured.')).toBeInTheDocument()
    })

    it('"Turn off backups" asks first, and Keep leaves them on', async () => {
      vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\b' })
      renderSettings()
      await openBackup()

      await userEvent.click(screen.getByRole('button', { name: /turn off backups/i }))
      expect(screen.getByText(/Backups already in this folder are kept/)).toBeInTheDocument()
      expect(clearBackupDestination).not.toHaveBeenCalled()

      await userEvent.click(screen.getByRole('button', { name: /keep backups on/i }))
      expect(clearBackupDestination).not.toHaveBeenCalled()
      expect(screen.getByTestId('backup-current')).toHaveTextContent('Backing up to D:\\b')
    })

    it('"Turn off" clears the destination after confirming', async () => {
      vi.mocked(getBackupDestination).mockResolvedValue({ destination: 'D:\\b' })
      renderSettings()
      await openBackup()

      await userEvent.click(screen.getByRole('button', { name: /turn off backups/i }))
      await userEvent.click(screen.getByRole('button', { name: 'Turn off' }))

      await waitFor(() => expect(screen.getByTestId('backup-current')).toHaveTextContent('Automatic backups are off.'))
      expect(clearBackupDestination).toHaveBeenCalledTimes(1)
      expect(screen.getByLabelText('Folder path')).toHaveValue('')
    })
  })
})
