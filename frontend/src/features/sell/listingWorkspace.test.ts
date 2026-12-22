import { afterEach, describe, expect, it, vi } from 'vitest'
import { realListingWorkspace } from './listingWorkspace'
const response = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })
afterEach(() => vi.unstubAllGlobals())
describe('real listing API contract', () => {
  it('posts one image multipart part with authorization and without a JSON content type or idempotency key', async () => {
    const fetcher = vi.fn().mockResolvedValue(response({ performanceId: null }))
    vi.stubGlobal('fetch', fetcher)
    const image = new File(['ticket'], 'ticket.png', { type: 'image/png' })
    await realListingWorkspace.ocrAutofill('token', image)
    const [url, options] = fetcher.mock.calls[0]
    expect(url).toBe('/api/listings/ocr-autofill')
    expect(options.method).toBe('POST')
    expect(Array.from(options.body.keys())).toEqual(['image'])
    expect(options.body.get('image')).toBe(image)
    expect(options.headers.get('Authorization')).toBe('Bearer token')
    expect(options.headers.has('Content-Type')).toBe(false)
    expect(options.headers.has('Idempotency-Key')).toBe(false)
    expect(fetcher).toHaveBeenCalledTimes(1)
  })
  it('실어 준 멱등키를 등록 요청의 Idempotency-Key 헤더로 보낸다(LIST-REG-009)', async () => {
    const fetcher = vi.fn().mockResolvedValue(response({ listingId: 1 }))
    vi.stubGlobal('fetch', fetcher)
    await realListingWorkspace.create('token', { performanceId: 1 }, 'draft-key-1')
    const [url, options] = fetcher.mock.calls[0]
    expect(url).toBe('/api/listings')
    expect(options.method).toBe('POST')
    expect(options.headers.get('Idempotency-Key')).toBe('draft-key-1')
  })
  it('uses fixed verified account schema and follows card cursors past deferred cards', async () => {
    const fetcher = vi.fn(async (url: string) => {
      if (url === '/api/users/me') return response({ id: 1, sellerStatus: 'ACTIVE', sellSuspendedUntil: null })
      if (url === '/api/linked-accounts') return response({ verified: { verified: true }, pending: null })
      if (url.includes('cursor=next')) return response({ items: [{ status: 'ACTIVE', revocation: 'NONE' }], nextCursor: null })
      return response({ items: [{ status: 'ACTIVE', revocation: 'DEFERRED' }], nextCursor: 'next' })
    })
    vi.stubGlobal('fetch', fetcher)
    expect(await realListingWorkspace.eligibility('token')).toEqual({ userId: 1, sellerStatus: 'ACTIVE', sellSuspendedUntil: null, verifiedAccount: true, activeCard: true })
    expect(fetcher.mock.calls.some(([url]) => url.includes('cursor=next'))).toBe(true)
  })
  it('sends filters and DELETE version in query while hide version stays in JSON', async () => {
    const fetcher = vi.fn().mockImplementation(() => Promise.resolve(response({ items: [], nextCursor: null })))
    vi.stubGlobal('fetch', fetcher)
    await realListingWorkspace.mine('token', { deleted: false, status: 'AVAILABLE', cursor: 'cursor+1' })
    expect(fetcher.mock.calls[0][0]).toBe('/api/listings/mine?deleted=false&status=AVAILABLE&cursor=cursor%2B1')
    fetcher.mockResolvedValueOnce(new Response(null, { status: 204 }))
    await realListingWorkspace.remove('token', 71, 9)
    expect(fetcher.mock.calls[1][0]).toBe('/api/listings/71?version=9')
    expect(fetcher.mock.calls[1][1]).toMatchObject({ method: 'DELETE' })
    await realListingWorkspace.hide('token', 71, 9)
    expect(fetcher.mock.calls[2][0]).toBe('/api/listings/71/hide')
    expect(JSON.parse(fetcher.mock.calls[2][1].body)).toEqual({ version: 9 })
  })
})
