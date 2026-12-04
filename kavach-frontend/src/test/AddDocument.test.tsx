import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router-dom'
import { AddDocument } from '../screens/AddDocument'
import client from '../api/client'

vi.mock('../api/client', () => ({ default: { get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() } }))

function renderScreen() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={qc}>
      <MemoryRouter initialEntries={['/add-document']}>
        <AddDocument />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

const fileInput = () => screen.getByLabelText('File') as HTMLInputElement
const pdf = (name = 'My Passport.pdf', size = 10) =>
  new File([new Uint8Array(size)], name, { type: 'application/pdf' })

describe('AddDocument', () => {
  beforeEach(() => vi.clearAllMocks())

  it('defaults the title from the filename without its extension', async () => {
    renderScreen()
    await userEvent.upload(fileInput(), pdf('My Passport.pdf'))
    expect(screen.getByLabelText('Title')).toHaveValue('My Passport')
  })

  it('does not overwrite a title the user already typed', async () => {
    renderScreen()
    await userEvent.type(screen.getByLabelText('Title'), 'Mine')
    await userEvent.upload(fileInput(), pdf('other.pdf'))
    expect(screen.getByLabelText('Title')).toHaveValue('Mine')
  })

  it('rejects a file over 50 MB before any request', async () => {
    renderScreen()
    const big = pdf('big.pdf', 1)
    Object.defineProperty(big, 'size', { value: 50 * 1024 * 1024 + 1 })
    await userEvent.upload(fileInput(), big)
    expect(screen.getByText('That file is too large. The limit is 50 MB.')).toBeInTheDocument()
    expect(client.post).not.toHaveBeenCalled()
  })

  it('rejects an unsupported type', async () => {
    renderScreen()
    await userEvent.upload(fileInput(), new File(['x'], 'doc.docx', { type: 'application/msword' }), { applyAccept: false })
    expect(screen.getByText(/not supported/)).toBeInTheDocument()
  })

  it('requires a file and a title', async () => {
    renderScreen()
    await userEvent.click(screen.getByRole('button', { name: 'Upload' }))
    expect(await screen.findByText('Required')).toBeInTheDocument()
    expect(client.post).not.toHaveBeenCalled()
  })

  it('rejects a title over 200 characters', async () => {
    renderScreen()
    await userEvent.upload(fileInput(), pdf())
    const title = screen.getByLabelText('Title')
    await userEvent.clear(title)
    await userEvent.click(title)
    await userEvent.paste('x'.repeat(201))
    await userEvent.click(screen.getByRole('button', { name: 'Upload' }))
    expect(await screen.findByText('At most 200 characters')).toBeInTheDocument()
    expect(client.post).not.toHaveBeenCalled()
  })

  it('uploads with a generic part filename and the chosen title', async () => {
    vi.mocked(client.post).mockResolvedValue({ data: { id: 1 } })
    renderScreen()
    await userEvent.upload(fileInput(), pdf('My Passport.pdf'))
    await userEvent.click(screen.getByRole('button', { name: 'Upload' }))

    await waitFor(() => expect(client.post).toHaveBeenCalled())
    const [url, form] = vi.mocked(client.post).mock.calls[0] as [string, FormData]
    expect(url).toBe('/documents')
    expect((form.get('file') as File).name).toBe('upload')
    expect(form.get('title')).toBe('My Passport')
  })

  it.each([
    [413, 'That file is too large. The limit is 50 MB.'],
    [415, 'That file type is not supported. Use a PDF, PNG, JPEG, GIF or WebP file.'],
  ])('shows the server %i message', async (status, message) => {
    vi.mocked(client.post).mockRejectedValue({ response: { status, data: {} } })
    renderScreen()
    await userEvent.upload(fileInput(), pdf())
    await userEvent.click(screen.getByRole('button', { name: 'Upload' }))
    expect(await screen.findByRole('alert')).toHaveTextContent(message)
  })
})
