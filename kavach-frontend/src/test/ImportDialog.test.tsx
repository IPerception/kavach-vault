import { useState } from 'react'
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ImportDialog } from '../components/ImportDialog'
import { importCsv, importVault } from '../api/credentials'

vi.mock('../api/credentials', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/credentials')>()),
  importCsv: vi.fn(),
  importVault: vi.fn(),
}))

function renderDialog(onOpenChange = vi.fn()) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const invalidate = vi.spyOn(client, 'invalidateQueries')
  render(
    <QueryClientProvider client={client}>
      <ImportDialog open onOpenChange={onOpenChange} />
    </QueryClientProvider>,
  )
  return { invalidate, onOpenChange }
}

describe('ImportDialog', () => {
  beforeEach(() => {
    vi.mocked(importCsv).mockReset()
    vi.mocked(importVault).mockReset()
  })

  it('sends a .csv file to importCsv and shows the result counts', async () => {
    vi.mocked(importCsv).mockResolvedValue({ imported: 3, skipped: 1 })
    const { invalidate } = renderDialog()
    const file = new File(['name,url\n'], 'logins.csv', { type: 'text/csv' })

    await userEvent.upload(screen.getByLabelText('Import file'), file)

    expect(await screen.findByText(/Import complete: 3 added, 1 skipped \(already exist\)\./)).toBeInTheDocument()
    expect(importCsv).toHaveBeenCalledWith(file)
    expect(importVault).not.toHaveBeenCalled()
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['credentials'] })
  })

  it('sends a .json file to importVault', async () => {
    vi.mocked(importVault).mockResolvedValue({ imported: 2, skipped: 0 })
    renderDialog()
    const payload = { version: 1, data: 'abc' }
    const file = new File([JSON.stringify(payload)], 'export.json', { type: 'application/json' })

    await userEvent.upload(screen.getByLabelText('Import file'), file)

    expect(await screen.findByText(/Import complete: 2 added\./)).toBeInTheDocument()
    expect(importVault).toHaveBeenCalledWith(payload, undefined)
    expect(importCsv).not.toHaveBeenCalled()
  })

  it('shows an error for an unreadable JSON file', async () => {
    renderDialog()
    const file = new File(['not json'], 'export.json', { type: 'application/json' })

    await userEvent.upload(screen.getByLabelText('Import file'), file)

    await waitFor(() =>
      expect(screen.getByText('Could not read file. Make sure it is a valid Kavach export.')).toBeInTheDocument(),
    )
    expect(importVault).not.toHaveBeenCalled()
  })

  it('reports Done through onOpenChange(false)', async () => {
    vi.mocked(importCsv).mockResolvedValue({ imported: 1, skipped: 0 })
    const { onOpenChange } = renderDialog()
    await userEvent.upload(screen.getByLabelText('Import file'), new File(['x'], 'a.csv'))

    await userEvent.click(await screen.findByRole('button', { name: 'Done' }))

    expect(onOpenChange).toHaveBeenCalledWith(false)
  })

  describe('version 2 files', () => {
    const v2 = { version: 2, kdf: 'PBKDF2WithHmacSHA256', iterations: 600000, salt: 'c2FsdA==', data: 'ZGF0YQ==' }
    const damaged = {
      response: { data: { detail: 'Could not open this file. The export password may be wrong, or the file may be damaged.' } },
    }

    async function chooseV2() {
      await userEvent.upload(
        screen.getByLabelText('Import file'),
        new File([JSON.stringify(v2)], 'export.json', { type: 'application/json' }),
      )
      return screen.findByLabelText('Export password')
    }

    it('asks for the export password before importing', async () => {
      vi.mocked(importVault).mockResolvedValue({ imported: 4, skipped: 0 })
      renderDialog()

      const field = await chooseV2()
      expect(importVault).not.toHaveBeenCalled()
      await userEvent.type(field, 'Exp0rt!Passw0rd')
      await userEvent.click(screen.getByRole('button', { name: 'Import' }))

      expect(await screen.findByText(/Import complete: 4 added\./)).toBeInTheDocument()
      expect(importVault).toHaveBeenCalledWith(v2, 'Exp0rt!Passw0rd')
    })

    it('keeps the file after a wrong password so the password can be retyped', async () => {
      vi.mocked(importVault).mockRejectedValueOnce(damaged).mockResolvedValueOnce({ imported: 1, skipped: 0 })
      renderDialog()

      await userEvent.type(await chooseV2(), 'wrong')
      await userEvent.click(screen.getByRole('button', { name: 'Import' }))

      expect(await screen.findByText(/password may be wrong, or the file may be damaged/)).toBeInTheDocument()
      const field = screen.getByLabelText('Export password')
      await userEvent.clear(field)
      await userEvent.type(field, 'Exp0rt!Passw0rd')
      await userEvent.click(screen.getByRole('button', { name: 'Import' }))

      expect(await screen.findByText(/Import complete: 1 added\./)).toBeInTheDocument()
      expect(importVault).toHaveBeenNthCalledWith(2, v2, 'Exp0rt!Passw0rd')
    })

    it('does not send an empty password', async () => {
      renderDialog()
      await chooseV2()
      await userEvent.click(screen.getByRole('button', { name: 'Import' }))
      expect(await screen.findByText('Enter the export password.')).toBeInTheDocument()
      expect(importVault).not.toHaveBeenCalled()
    })

    it('Cancel forgets the file and the password', async () => {
      renderDialog()
      await userEvent.type(await chooseV2(), 'secret')
      await userEvent.click(screen.getByRole('button', { name: 'Cancel' }))

      expect(screen.queryByLabelText('Export password')).not.toBeInTheDocument()
      expect(screen.getByRole('button', { name: /Choose file/ })).toBeInTheDocument()
    })

    it('forgets the password when the dialog is closed', async () => {
      function Harness() {
        const [open, setOpen] = useState(true)
        return (
          <QueryClientProvider client={new QueryClient()}>
            <button onClick={() => setOpen(true)}>reopen</button>
            <ImportDialog open={open} onOpenChange={setOpen} />
          </QueryClientProvider>
        )
      }
      render(<Harness />)
      await userEvent.type(await chooseV2(), 'secret')
      await userEvent.keyboard('{Escape}')
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
      await userEvent.click(screen.getByText('reopen'))

      expect(await screen.findByRole('button', { name: /Choose file/ })).toBeInTheDocument()
      expect(screen.queryByLabelText('Export password')).not.toBeInTheDocument()
    })
  })
})
