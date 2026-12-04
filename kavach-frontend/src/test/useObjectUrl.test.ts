import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { renderHook } from '@testing-library/react'
import { useObjectUrl } from '../hooks/useObjectUrl'

describe('useObjectUrl', () => {
  beforeEach(() => {
    let n = 0
    URL.createObjectURL = vi.fn(() => `blob:test/${++n}`)
    URL.revokeObjectURL = vi.fn()
  })
  afterEach(() => vi.restoreAllMocks())

  it('creates a URL for the blob and revokes it on unmount', () => {
    const blob = new Blob(['x'])
    const { result, unmount } = renderHook(() => useObjectUrl(blob))

    expect(result.current).toBe('blob:test/1')
    expect(URL.revokeObjectURL).not.toHaveBeenCalled()

    unmount()
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test/1')
  })

  it('revokes the old URL when the blob changes or is dropped', () => {
    const a = new Blob(['a'])
    const b = new Blob(['b'])
    const { result, rerender } = renderHook(({ blob }: { blob: Blob | null }) => useObjectUrl(blob), {
      initialProps: { blob: a as Blob | null },
    })
    expect(result.current).toBe('blob:test/1')

    rerender({ blob: b })
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test/1')
    expect(result.current).toBe('blob:test/2')

    rerender({ blob: null })
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test/2')
    expect(result.current).toBeNull()
  })
})
