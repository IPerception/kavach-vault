import { describe, it, expect } from 'vitest'
import type { AxiosAdapter, InternalAxiosRequestConfig } from 'axios'
import client from '../api/client'

// Runs the REAL axios request pipeline (transformRequest + headers) and captures what would be
// sent, instead of mocking the client. Other tests mock it, which is how a forced JSON
// Content-Type turning FormData uploads into "{}" (415 from the server) went unnoticed.
function capture() {
  const seen: InternalAxiosRequestConfig[] = []
  const adapter: AxiosAdapter = async (config) => {
    seen.push(config)
    return { data: {}, status: 200, statusText: 'OK', headers: {}, config }
  }
  return { seen, adapter }
}

describe('api client request encoding', () => {
  it('sends FormData untouched so the browser encodes it as multipart', async () => {
    const { seen, adapter } = capture()
    const form = new FormData()
    form.append('file', new Blob(['%PDF-1.7'], { type: 'application/pdf' }), 'upload')
    form.append('title', 'Lab guide')

    await client.post('/documents', form, { adapter })

    expect(seen[0].data).toBeInstanceOf(FormData)
    expect(String(seen[0].headers.getContentType() ?? '')).not.toContain('application/json')
  })

  it('still sends plain objects as JSON', async () => {
    const { seen, adapter } = capture()

    await client.post('/credentials/1/reveal', { otp: '123456' }, { adapter })

    expect(seen[0].data).toBe('{"otp":"123456"}')
    expect(String(seen[0].headers.getContentType())).toContain('application/json')
  })
})
