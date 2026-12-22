import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Link, MemoryRouter, Route, Routes, useNavigate } from 'react-router'
import { ApiError } from '../../api'
import { AdminDisputesView, AdminGate } from './Pages'
import { createAdminPreview } from './preview'
import type { AdminDisputeApi, DecisionResult } from './api'

const auth = vi.hoisted(() => ({ token: 'admin-token' as string | null, role: 'ADMIN' as string | null, loading: false }))
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => auth }))
let preview: ReturnType<typeof createAdminPreview>
function Nav() { const navigate = useNavigate(); return <><button onClick={() => navigate(-1)}>뒤로</button><Link to="/admin/disputes/89">다른 분쟁</Link></> }
function open(path = '/admin/disputes', api: AdminDisputeApi = preview.api) {
  return render(<MemoryRouter initialEntries={[path]}><Nav /><Routes>
    <Route path="/admin/disputes" element={<AdminGate><AdminDisputesView api={api} token="admin-token" base="/admin/disputes" /></AdminGate>} />
    <Route path="/admin/disputes/:disputeId" element={<AdminGate><AdminDisputesView api={api} token="admin-token" base="/admin/disputes" /></AdminGate>} />
    <Route path="/login" element={<p>로그인 화면</p>} />
  </Routes></MemoryRouter>)
}
beforeEach(() => {
  preview = createAdminPreview(); Object.assign(auth, { role: 'ADMIN', token: 'admin-token', loading: false })
  for (const method of ['showModal', 'close']) Object.defineProperty(HTMLDialogElement.prototype, method, { configurable: true, value: function(this: HTMLDialogElement) { if (method === 'showModal') this.setAttribute('open', ''); else this.removeAttribute('open') } })
  Object.defineProperty(URL, 'createObjectURL', { configurable: true, value: vi.fn(() => 'blob:example') })
  Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, value: vi.fn() })
})
afterEach(() => { cleanup(); vi.restoreAllMocks() })
async function confirm(label = '전액 환불 승인') {
  fireEvent.click(await screen.findByRole('button', { name: label }))
  const dialog = screen.getByRole('dialog')
  expect(dialog).toHaveTextContent('분쟁 88 · 주문 9088')
  fireEvent.click(within(dialog).getByRole('button', { name: '판정 확정' }))
}
describe('admin dispute review', () => {
  it('loads queue with actual identifiers, changes status and cursor then back', async () => {
    const list = vi.spyOn(preview.api, 'list'); open()
    await screen.findByRole('link', { name: '예시 공연 88' })
    expect(screen.getAllByText('구매자 콘서트가자 · 판매자 티켓정리')).toHaveLength(2)
    expect(screen.getByText('분쟁 번호 88 · 주문 번호 9088 · 회원 번호 4021(구매자) · 3110(판매자)')).toBeInTheDocument()
    expect(screen.getAllByText(/결제 203,000원/)).toHaveLength(2)
    fireEvent.click(screen.getByRole('button', { name: '다음 페이지' }))
    await screen.findByRole('link', { name: '예시 공연 90' })
    expect(list).toHaveBeenLastCalledWith('admin-token', 'OPEN', 'preview-page-2')
    fireEvent.click(screen.getByRole('button', { name: '뒤로' }))
    await screen.findByRole('link', { name: '예시 공연 88' })
    fireEvent.change(screen.getByLabelText('분쟁 상태'), { target: { value: 'RESOLVED' } })
    await screen.findByText('해당 상태의 분쟁이 없습니다.')
  })
  it.each(['USER', null])('denies role %s without requesting admin data', async role => {
    auth.role = role; const list = vi.spyOn(preview.api, 'list'); open()
    expect(screen.getByRole('alert')).toBeInTheDocument(); expect(list).not.toHaveBeenCalled()
  })
  it('redirects missing authentication to login', () => { auth.token = null; open('/admin/disputes/88'); expect(screen.getByText('로그인 화면')).toBeInTheDocument() })
  it.each(['401', '403', '404', '목록'])('handles queue %s and retries reads', async fault => {
    preview.setFault(fault); open(); await screen.findByRole('alert')
    if (fault === '401') expect(screen.getByRole('link', { name: '다시 로그인' })).toHaveAttribute('href', '/login')
    else { preview.setFault(''); fireEvent.click(screen.getByRole('button', { name: '다시 조회' })); await screen.findByRole('link', { name: '예시 공연 88' }) }
  })
  it('renders detail, related members and no unnecessary personal fields', async () => {
    open('/admin/disputes/88'); await screen.findByText('구매자 예시'); await screen.findByText('판매자 예시')
    expect(screen.getByText(/통로를 사이에 둔/)).toBeInTheDocument()
    // 충돌 뒤 다시 읽었는지 확인하는 표지일 뿐이다. 화면 낭독기가 `version 0`을 읽어 주면 안 된다.
    expect(screen.getByText('version 0 · orderVersion 2')).not.toBeVisible()
    expect(screen.queryByText('preview@example.test')).not.toBeInTheDocument()
  })
  it('loads the linked trade chat as read-only dispute evidence', async () => {
    const chat = vi.spyOn(preview.api, 'chat')
    open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('tab', { name: '거래 채팅' }))
    await screen.findByText('좌석이 연석이 아닌 것 같습니다.')
    expect(screen.getByText('티켓 정보는 안내드린 내용과 같습니다.')).toBeInTheDocument()
    expect(screen.getByText(/조회해도 당사자의 읽음 상태는 바뀌지 않습니다/)).toBeInTheDocument()
    expect(chat).toHaveBeenCalledWith('admin-token', 88, undefined)
  })
  it.each(['상세', '주문', '404'])('handles detail/order failure %s without decision controls', async fault => {
    preview.setFault(fault); open('/admin/disputes/88'); await screen.findByRole('alert')
    expect(screen.queryByRole('button', { name: '전액 환불 승인' })).not.toBeInTheDocument()
    preview.setFault(''); fireEvent.click(screen.getByRole('button', { name: '다시 조회' })); await screen.findByText('구매자 예시')
  })
  it('handles member failure independently and retries', async () => {
    preview.setFault('회원'); open('/admin/disputes/88'); await screen.findByText('제출 증빙')
    await waitFor(() => expect(screen.getAllByRole('alert')).toHaveLength(2))
    preview.setFault(''); fireEvent.click(screen.getAllByRole('button', { name: '다시 조회' })[0]); await screen.findByText('구매자 예시')
  })
  it('loads protected evidence with common preview and releases URLs', async () => {
    const evidence = vi.spyOn(preview.api, 'evidence'); const view = open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('button', { name: '증빙 확인' }))
    await screen.findByAltText('좌석_증빙_긴파일명_확인용.png')
    expect(evidence).toHaveBeenCalledWith('admin-token', 88, 301)
    // 다운로드 링크는 미리보기와 다른 렌더에서 붙는다 — 느린 CI에서 미리보기만 있고 링크가 아직 없었다.
    await waitFor(() => expect(screen.getByRole('link', { name: '파일 다운로드' })).toHaveAttribute('href', 'blob:example'))
    view.unmount(); expect(URL.revokeObjectURL).toHaveBeenCalled()
  })
  it('evidence failure does not remove detail and can retry', async () => {
    preview.setFault('증빙'); open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('button', { name: '증빙 확인' })); await screen.findByRole('alert')
    expect(screen.getByText('주문 9088')).toBeInTheDocument()
    preview.setFault(''); fireEvent.click(screen.getByRole('button', { name: '다시 조회' })); await screen.findByRole('link', { name: '파일 다운로드' })
  })
  it.each([['전액 환불 승인', 'BUYER_WON'], ['환불 거절', 'SELLER_WON']])('confirms %s then reloads detail and queue', async (label, result) => {
    const resolve = vi.spyOn(preview.api, 'resolve'); const detail = vi.spyOn(preview.api, 'detail')
    open('/admin/disputes/88'); await confirm(label)
    await screen.findByText(/판정 요청이 처리되었습니다/)
    await waitFor(() => expect(screen.getByRole('button', { name: label })).toBeDisabled())
    expect(resolve).toHaveBeenCalledWith('admin-token', 88, { version: 0, orderVersion: 2, resolution: result, note: '' }, expect.any(String))
    expect(detail).toHaveBeenCalledTimes(2)
    fireEvent.click(screen.getByRole('link', { name: '분쟁 목록으로' }))
    await screen.findByRole('link', { name: '예시 공연 89' })
    expect(screen.queryByRole('link', { name: '예시 공연 88' })).not.toBeInTheDocument()
  })
  // 판정은 되돌릴 수 없다. 판매자에게 무엇이 걸리는지 모르고 누르면 안 된다(ESCROW-PT-004·AP-ORDER-006).
  it('환불 승인 확인창이 판매자 귀책 사유면 페널티 금액을 말한다', async () => {
    const detail = preview.api.detail
    vi.spyOn(preview.api, 'detail').mockImplementation(async (token, id) => ({ ...await detail(token, id), reason: 'TICKET_NOT_DELIVERED' }))
    open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('button', { name: '전액 환불 승인' }))
    expect(screen.getByRole('dialog')).toHaveTextContent('판매자 카드에 페널티 20,300원(결제 총액의 10%)을 청구합니다.')
  })
  it('환불 승인 확인창이 허위 연석이면 판매 정지를 말하고 페널티는 말하지 않는다', async () => {
    open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('button', { name: '전액 환불 승인' }))
    const dialog = screen.getByRole('dialog')
    expect(dialog).toHaveTextContent('판매자에게 판매 정지가 걸립니다.')
    expect(dialog).not.toHaveTextContent('페널티')
  })
  it('기타 사유의 환불 승인과 환불 거절은 판매자 처분을 말하지 않는다', async () => {
    const detail = preview.api.detail
    vi.spyOn(preview.api, 'detail').mockImplementation(async (token, id) => ({ ...await detail(token, id), reason: 'OTHER' }))
    open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('button', { name: '전액 환불 승인' }))
    expect(screen.getByRole('dialog')).not.toHaveTextContent(/페널티|판매 정지/)
  })
  it('blocks pending duplicates and keeps success unconfirmed', async () => {
    let finish!: (r: DecisionResult) => void
    const resolve = vi.spyOn(preview.api, 'resolve').mockImplementation(() => new Promise(r => { finish = r }))
    open('/admin/disputes/88'); await confirm()
    const btn = screen.getByRole('button', { name: '판정 처리 중' }); fireEvent.click(btn); expect(btn).toBeDisabled()
    expect(resolve).toHaveBeenCalledTimes(1); expect(screen.queryByText(/판정 요청이 처리되었습니다/)).not.toBeInTheDocument()
    await act(async () => finish({ disputeId: 88, status: 'RESOLVED', resolution: 'BUYER_WON', version: 1 }))
  })
  it.each(['version', 'orderVersion'])('reloads on %s conflict, never repeats decision automatically', async field => {
    preview.setFault(field); const resolve = vi.spyOn(preview.api, 'resolve'); open('/admin/disputes/88'); await confirm()
    await screen.findByText(/최신 상태가 변경되었습니다/)
    await screen.findByText(field === 'version' ? 'version 1 · orderVersion 2' : 'version 0 · orderVersion 3')
    expect(resolve).toHaveBeenCalledTimes(1)
    await confirm(); await screen.findByText(/판정 요청이 처리되었습니다/)
    expect(resolve).toHaveBeenCalledTimes(2)
  })
  it('does not retry ambiguous network mutation and preserves note for reconsideration', async () => {
    preview.setFault('판정'); const resolve = vi.spyOn(preview.api, 'resolve'); open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('button', { name: '전액 환불 승인' }))
    fireEvent.change(screen.getByLabelText('판정 메모 (선택)'), { target: { value: '검토 메모' } })
    fireEvent.click(screen.getByRole('button', { name: '판정 확정' })); await screen.findByText(/자동 재전송하지 않았습니다/)
    expect(resolve).toHaveBeenCalledTimes(1)
    fireEvent.click(await screen.findByRole('button', { name: '전액 환불 승인' })); expect(screen.getByLabelText('판정 메모 (선택)')).toHaveValue('검토 메모')
  })
  it('stores and displays the administrator decision note after resolution', async () => {
    open('/admin/disputes/88')
    fireEvent.click(await screen.findByRole('button', { name: '전액 환불 승인' }))
    fireEvent.change(screen.getByLabelText('판정 메모 (선택)'), { target: { value: ' 증빙과 대화가 일치합니다. ' } })
    fireEvent.click(screen.getByRole('button', { name: '판정 확정' }))
    await screen.findByText('판정 메모: 증빙과 대화가 일치합니다.')
    expect(screen.getByText(/관리자 9001/)).toBeInTheDocument()
  })
  it('discards old detail when navigating while request is pending', async () => {
    let finish!: (r: Awaited<ReturnType<AdminDisputeApi['detail']>>) => void
    const old = await preview.api.detail('admin-token', 88)
    vi.spyOn(preview.api, 'detail').mockImplementationOnce(() => new Promise(r => { finish = r }))
    open('/admin/disputes/88'); fireEvent.click(screen.getByRole('link', { name: '다른 분쟁' }))
    await screen.findByText('주문 9089'); await act(async () => finish(old))
    expect(screen.queryByText('주문 9088')).not.toBeInTheDocument()
  })
  it('supports direct URL and fresh mount without queue state', async () => {
    const view = open('/admin/disputes/89'); await screen.findByText('주문 9089'); view.unmount()
    open('/admin/disputes/89'); await screen.findByText('판매자 예시')
  })
  it('rejects invalid identifier before network access', () => {
    const detail = vi.spyOn(preview.api, 'detail'); open('/admin/disputes/not-an-id')
    expect(screen.getByRole('alert')).toHaveTextContent('분쟁을 찾을 수 없습니다.'); expect(detail).not.toHaveBeenCalled()
  })
  it('handles a missing member with its own 404 error', async () => {
    vi.spyOn(preview.api, 'user').mockRejectedValue(new ApiError(404, 'USER_NOT_FOUND', '회원을 찾을 수 없습니다.'))
    open('/admin/disputes/88'); await waitFor(() => expect(screen.getAllByText('회원을 찾을 수 없습니다.')).toHaveLength(2))
  })
})
