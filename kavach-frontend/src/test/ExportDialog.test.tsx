import { useState } from 'react'
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { ExportDialog } from '../components/ExportDialog'
import { exportVault } from '../api/credentials'
import { saveBlob } from '../lib/download'

vi.mock('../api/credentials', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/credentials')>()),
  exportVault: vi.fn(),
}))
vi.mock('../lib/download', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../lib/download')>()),
  saveBlob: vi.fn(),
}))

const PASSWORD = 'Exp0rt!Passw0rd'
const FILE = { version: 2, kdf: 'PBKDF2WithHmacSHA256', iterations: 600000, salt: 'c2FsdA==', data: 'ZGF0YQ==' }

function Harness() {
  const [open, setOpen] = useState(true)
  return (
    <>
      <button onClick={() => setOpen(true)}>reopen</button>
      <ExportDialog open={open} onOpenChange={setOpen} />
    </>
  )
}

async function fill(password = PASSWORD, repeat = PASSWORD, code = '123456') {
  await userEvent.type(await screen.findByLabelText('Export password'), password)
  await userEvent.type(screen.getByLabelText('Repeat export password'), repeat)
  if (code) await userEvent.type(screen.getByLabelText('Authenticator code'), code)
}

describe('ExportDialog', () => {
  beforeEach(() => {
    vi.mocked(exportVault).mockReset()
    vi.mocked(saveBlob).mockReset()
  })

  it('says what is and is not included, and what losing the password means', async () => {
    render(<Harness />)
    expect(await screen.findByText(/Documents are not included/)).toBeInTheDocument()
    expect(screen.getByText(/Backup destination/)).toBeInTheDocument()
    expect(screen.getByText(/If you lose this password, the file cannot be opened/)).toBeInTheDocument()
  })

  it('exports with the password and code, saves the file and closes', async () => {
    vi.mocked(exportVault).mockResolvedValue(FILE)
    render(<Harness />)

    await fill()
    await userEvent.click(screen.getByRole('button', { name: 'Export' }))

    await waitFor(() => expect(saveBlob).toHaveBeenCalledTimes(1))
    expect(exportVault).toHaveBeenCalledWith(PASSWORD, '123456')
    const [blob, name] = vi.mocked(saveBlob).mock.calls[0]
    expect(await blob.text()).toContain('"version": 2')
    expect(name).toMatch(/^kavach-export-\d{4}-\d{2}-\d{2}\.json$/)
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  })

  it('refuses mismatched passwords without calling the server', async () => {
    render(<Harness />)
    await fill(PASSWORD, 'Different!Passw0rd')
    await userEvent.click(screen.getByRole('button', { name: 'Export' }))

    expect(await screen.findByText('Passwords do not match')).toBeInTheDocument()
    expect(exportVault).not.toHaveBeenCalled()
  })

  it('refuses a weak password without calling the server', async () => {
    render(<Harness />)
    await fill('short1!A', 'short1!A')
    await userEvent.click(screen.getByRole('button', { name: 'Export' }))

    expect(await screen.findByText(/at least 12 characters/)).toBeInTheDocument()
    expect(exportVault).not.toHaveBeenCalled()
  })

  it('does not count an accented letter as a special character (the backend does not)', async () => {
    render(<Harness />)
    await fill('Passw\u00e9rd12345', 'Passw\u00e9rd12345')
    await userEvent.click(screen.getByRole('button', { name: 'Export' }))

    expect(await screen.findByText(/at least 12 characters/)).toBeInTheDocument()
    expect(exportVault).not.toHaveBeenCalled()
  })

  it('needs a code', async () => {
    render(<Harness />)
    await fill(PASSWORD, PASSWORD, '')
    await userEvent.click(screen.getByRole('button', { name: 'Export' }))

    expect(await screen.findByText(/Enter the 6-digit code/)).toBeInTheDocument()
    expect(exportVault).not.toHaveBeenCalled()
  })

  it.each([
    [{ response: { status: 401, data: { detail: 'Invalid code' } } }, 'Invalid code'],
    [{ response: { status: 401, data: { code: 'CODE_ALREADY_USED' } } }, 'This code was already used. Wait for the next one.'],
    [{ response: { status: 429, data: {} } }, 'Too many wrong codes. Try again in a few minutes.'],
  ])('shows the server message for a bad code and keeps the dialog for a retry', async (error, message) => {
    vi.mocked(exportVault).mockRejectedValueOnce(error).mockResolvedValueOnce(FILE)
    render(<Harness />)

    await fill()
    await userEvent.click(screen.getByRole('button', { name: 'Export' }))

    expect(await screen.findByText(message)).toBeInTheDocument()
    expect(saveBlob).not.toHaveBeenCalled()
    expect(screen.getByLabelText('Authenticator code')).toHaveValue('')
    expect(screen.getByLabelText('Export password')).toHaveValue(PASSWORD)

    await userEvent.type(screen.getByLabelText('Authenticator code'), '654321')
    await userEvent.click(screen.getByRole('button', { name: 'Export' }))
    await waitFor(() => expect(saveBlob).toHaveBeenCalledTimes(1))
    expect(exportVault).toHaveBeenLastCalledWith(PASSWORD, '654321')
  })

  it('clears every field when the dialog is closed', async () => {
    render(<Harness />)
    await fill()
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())

    await userEvent.click(screen.getByText('reopen'))

    expect(await screen.findByLabelText('Export password')).toHaveValue('')
    expect(screen.getByLabelText('Repeat export password')).toHaveValue('')
    expect(screen.getByLabelText('Authenticator code')).toHaveValue('')
  })
})
