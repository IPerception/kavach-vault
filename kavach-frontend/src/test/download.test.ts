import { describe, it, expect, vi, beforeEach } from 'vitest'
import { downloadName, saveBlob, REVOKE_DELAY_MS } from '../lib/download'

describe('downloadName', () => {
  it('keeps a plain title and adds the extension for the type', () => {
    expect(downloadName('Passport scan', 'application/pdf')).toBe('Passport scan.pdf')
    expect(downloadName('Photo', 'image/jpeg')).toBe('Photo.jpg')
  })

  it('strips path and header characters', () => {
    expect(downloadName('../../etc/passwd"\r\n', 'image/png')).not.toMatch(/[/\\"\r\n]/)
    expect(downloadName('///', 'image/png')).toBe('document.png')
  })
})

describe('saveBlob', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    URL.createObjectURL = vi.fn(() => 'blob:dl/1')
    URL.revokeObjectURL = vi.fn()
  })

  it('clicks a temporary download link and revokes the URL shortly after', () => {
    const clicks: { href: string; download: string }[] = []
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      clicks.push({ href: this.href, download: this.download })
      expect(URL.revokeObjectURL).not.toHaveBeenCalled()
    })

    saveBlob(new Blob(['x']), 'a.pdf')

    expect(clicks).toEqual([{ href: 'blob:dl/1', download: 'a.pdf' }])
    expect(document.querySelector('a[download]')).toBeNull()
    // Not in the same tick: the browser may still be starting the download.
    expect(URL.revokeObjectURL).not.toHaveBeenCalled()
    vi.advanceTimersByTime(REVOKE_DELAY_MS)
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:dl/1')
    vi.useRealTimers()
  })
})
