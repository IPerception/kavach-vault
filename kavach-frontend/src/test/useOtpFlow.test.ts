import { describe, it, expect, vi, beforeEach } from 'vitest'
import { renderHook, act } from '@testing-library/react'
import { useOtpFlow } from '../hooks/useOtpFlow'
import { revealPassword } from '../api/credentials'

vi.mock('../api/credentials', () => ({ revealPassword: vi.fn() }))

async function submitWith(rejection: unknown) {
  vi.mocked(revealPassword).mockRejectedValue(rejection)
  const { result } = renderHook(() => useOtpFlow(1))
  act(() => result.current.open())
  await act(async () => { await result.current.submitCode('123456') })
  return result.current
}

describe('useOtpFlow errors', () => {
  beforeEach(() => vi.clearAllMocks())

  it('reveals the password on success', async () => {
    vi.mocked(revealPassword).mockResolvedValue({ password: 'pw' })
    const { result } = renderHook(() => useOtpFlow(1))
    await act(async () => { await result.current.submitCode('123456') })
    expect(result.current.state).toBe('revealed')
    expect(result.current.password).toBe('pw')
  })

  it('tells the user a replayed code was already used', async () => {
    const flow = await submitWith({ response: { status: 401, data: { code: 'CODE_ALREADY_USED', detail: 'x' } } })
    expect(flow.error).toBe('This code was already used. Wait for the next one.')
    expect(flow.state).toBe('awaiting-code')
  })

  it('shows the lockout message on 429', async () => {
    const flow = await submitWith({ response: { status: 429, data: { detail: 'whatever' } } })
    expect(flow.error).toBe('Too many wrong codes. Try again in a few minutes.')
  })

  it('keeps the server detail for a plain wrong code', async () => {
    const flow = await submitWith({ response: { status: 401, data: { detail: 'Invalid or expired OTP' } } })
    expect(flow.error).toBe('Invalid or expired OTP')
  })
})
