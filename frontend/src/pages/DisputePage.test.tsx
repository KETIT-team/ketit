import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider, useParams } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, type Order } from '../api'
import App from '../App'
import * as auth from '../auth/AuthProvider'
import { StoreProvider } from '../data/store'
import * as workspace from '../features/disputes/workspace'
import DisputePage from './DisputePage'

// 이탈 경고(`UnsavedChangesGuard`)가 `useBlocker`를 쓰므로 데이터 라우터로 띄운다 — 실제 앱(main.tsx)과 같다.
function renderAt(path: string, previous?: string) {
  const router = createMemoryRouter([{ path: '*', element: <App /> }], { initialEntries: previous ? [previous, path] : [path] })
  return { ...render(<StoreProvider><RouterProvider router={router} /></StoreProvider>), router }
}

const submit = () => screen.getByRole('button', { name: '이 사유로 문제 신고 접수하기' })

describe('DisputePage', () => {
  it('takes 3 images and one MP4, rejects the rest, and drops one at a time', async () => {
    const user = userEvent.setup()
    renderAt('/trade/order-1/dispute')
    const input = screen.getByLabelText('증빙 파일 선택')
    const png = (name: string, mb = 0) =>
      new File([new Uint8Array(mb * 1024 * 1024)], name, { type: 'image/png' })
    const count = () => screen.getByText(/^선택한 파일/).textContent

    await user.upload(input, [png('a.png'), png('b.png')])
    expect(count()).toBe('선택한 파일 2개')

    // ESCROW-DISPUTE-003은 이미지 말고 MP4 1개도 받는다. accept="image/*"가 막고 있었다.
    await user.upload(input, [new File([new Uint8Array(8)], 'c.mp4', { type: 'video/mp4' })])
    expect(count()).toBe('선택한 파일 3개')

    // MIME 거부 경로는 여기서 태우지 않는다 — accept 속성이 picker 단계에서
    // 이미 걸러 change 이벤트가 오지 않는다. 컴포넌트의 가드는 드래그·드롭과
    // `모든 파일`로 연 OS 다이얼로그 대비로 남긴다.
    await user.upload(input, [png('big.png', 6)])
    expect(screen.getByRole('alert')).toHaveTextContent('5MB 이하로 선택해주세요.')
    // 흰 배경 위 오렌지 글자는 3.05:1로 AA 미달이다 — 오렌지는 판, 글자는 ink.
    expect(screen.getByRole('alert')).toHaveClass('bg-orange-soft', 'text-ink')
    expect(screen.getByRole('alert')).not.toHaveClass('text-orange')
    expect(count()).toBe('선택한 파일 3개')

    // 전에는 하나를 빼려면 전부 다시 골라야 했다.
    await user.click(screen.getByRole('button', { name: 'a.png 빼기' }))
    expect(count()).toBe('선택한 파일 2개')
  })

  it('lists the six fixed reasons and the escrow hold warning', () => {
    renderAt('/trade/order-1/dispute')
    expect(
      screen.getByRole('heading', { level: 1, name: '거래 문제 신고 (분쟁)' }),
    ).toBeInTheDocument()
    expect(screen.getByText('접수 즉시 정산이 보류돼요')).toBeInTheDocument()
    expect(screen.getAllByRole('radio')).toHaveLength(6)
    expect(
      screen.getByRole('radio', { name: '허위 연석 (지정석 연석 보증 불일치)' }),
    ).toBeInTheDocument()
    expect(screen.getByText(/사진 최대 3개.*동영상 최대 1개.*영상 30초 이하/)).toBeInTheDocument()
    expect(screen.getByText('관리자 분쟁 조정 절차')).toBeInTheDocument()
  })

  it('preselects no reason and refuses a submission without one', async () => {
    const user = userEvent.setup()
    renderAt('/trade/order-1/dispute')
    for (const radio of screen.getAllByRole('radio')) expect(radio).not.toBeChecked()
    await user.click(submit())
    expect(screen.getByRole('alert')).toHaveTextContent('신고 사유를 선택해주세요.')
    // 상태는 그대로 — 화면도 그대로다.
    expect(submit()).toBeInTheDocument()
  })

  it('refuses a reason with no detail text', async () => {
    const user = userEvent.setup()
    renderAt('/trade/order-1/dispute')
    await user.click(screen.getByRole('radio', { name: '기한 내 티켓 미전달' }))
    await user.click(submit())
    expect(screen.getByRole('alert')).toHaveTextContent('상세 내용을 입력해주세요.')
    expect(submit()).toBeInTheDocument()
  })

  it('creates an OPEN dispute and shows its server-shaped detail', async () => {
    const user = userEvent.setup()
    renderAt('/trade/order-1/dispute')
    await user.click(screen.getByRole('radio', { name: '현장 입장 불가·중복 또는 무효 티켓' }))
    await user.type(screen.getByRole('textbox'), '입장이 거부됐어요.')
    await user.click(submit())
    expect(await screen.findByRole('heading', { level: 1, name: '문제 신고 상세' })).toBeInTheDocument()
    expect(await screen.findByText('검토 중')).toBeInTheDocument()
    expect(screen.getByText('입장이 거부됐어요.')).toBeInTheDocument()
  })

  it('leaves a DISPUTED order with no confirm control and no way back out', async () => {
    const user = userEvent.setup()
    renderAt('/trade/order-1/dispute')
    await user.click(screen.getByRole('radio', { name: '기타 분쟁 사유' }))
    await user.type(screen.getByRole('textbox'), '기타 사유입니다.')
    await user.click(submit())
    expect(screen.queryByRole('button', { name: '구매확정하기' })).not.toBeInTheDocument()
    expect(
      screen.queryByRole('link', { name: '문제 신고' }),
    ).not.toBeInTheDocument()
    // 자동 구매확정 안내도 사라진다 (DISPUTED 동안 거부된다).
    expect(screen.queryByText('현장 입장 확인을 위함이며')).not.toBeInTheDocument()
  })

  it('keeps the escrow money held while DISPUTED', async () => {
    const user = userEvent.setup()
    renderAt('/trade/order-1/dispute')
    await user.click(screen.getByRole('radio', { name: '티켓 정보 불일치' }))
    await user.type(screen.getByRole('textbox'), '좌석이 달라요.')
    await user.click(submit())
    expect(await screen.findByText(/결과 전까지 정산과 환불이 보류됩니다/)).toBeInTheDocument()
  })

  it('작성 중 나가려 하면 한 번 더 묻고, 계속 작성하면 입력이 남는다', async () => {
    const user = userEvent.setup()
    const { router } = renderAt('/trade/order-1/dispute', '/trade/order-1')
    await user.click(screen.getByRole('radio', { name: '티켓 정보 불일치' }))
    await user.type(screen.getByRole('textbox'), '좌석이 달라요.')
    await act(async () => { await router.navigate(-1) })
    expect(await screen.findByRole('dialog', { name: '입력 중인 내용을 삭제할까요?' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '계속 작성' }))
    expect(router.state.location.pathname).toBe('/trade/order-1/dispute')
    expect(screen.getByRole('textbox')).toHaveValue('좌석이 달라요.')
    await act(async () => { await router.navigate(-1) })
    await user.click(await screen.findByRole('button', { name: '나가기' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/trade/order-1'))
  })

  it('아무것도 입력하지 않았으면 묻지 않고 바로 나간다', async () => {
    const { router } = renderAt('/trade/order-1/dispute', '/trade/order-1')
    await act(async () => { await router.navigate(-1) })
    expect(router.state.location.pathname).toBe('/trade/order-1')
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })

  it('접수에 성공하면 상세로 가는 이동을 막지 않는다', async () => {
    const user = userEvent.setup()
    const { router } = renderAt('/trade/order-1/dispute', '/trade/order-1')
    await user.click(screen.getByRole('radio', { name: '기타 분쟁 사유' }))
    await user.type(screen.getByRole('textbox'), '기타 사유입니다.')
    await user.click(submit())
    expect(await screen.findByRole('heading', { level: 1, name: '문제 신고 상세' })).toBeInTheDocument()
    expect(router.state.location.pathname).toMatch(/^\/disputes\//)
    expect(screen.queryByRole('dialog', { name: '입력 중인 내용을 삭제할까요?' })).not.toBeInTheDocument()
  })

  it('redirects an unknown order id to the market home', () => {
    renderAt('/trade/nope/dispute')
    expect(screen.getByRole('heading', { level: 1, name: '마켓' })).toBeInTheDocument()
  })
})

/**
 * 분쟁 알림(접수·판정)의 푸시 경로는 `/trade/{주문}/dispute`다. 이미 분쟁이 있는 주문이면
 * 신고 불가 오류 대신 그 분쟁으로 보내야 한다. 주문 상세의 분쟁 요약은 비어 오므로
 * 분쟁 번호는 내 분쟁 목록에서 찾는다.
 */
describe('DisputePage — 이미 분쟁이 있는 주문', () => {
  afterEach(() => vi.restoreAllMocks())

  const order = (status: Order['status']): Order => ({
    id: 9107, listingId: 1, buyerId: 7, sellerId: 8, status, unitPrice: 0, quantity: 1, shippingFee: 0,
    totalAmount: 0, pointsUsed: 0, cardChargedAmount: 0, version: 3, allowedActions: [],
  })
  const signedInAs = (id: number) => vi.spyOn(auth, 'useAuth').mockReturnValue({
    token: 'token', loading: false, user: { id } as NonNullable<ReturnType<typeof auth.useAuth>['user']>,
    login: async () => undefined, signup: async () => undefined, logout: async () => undefined, refreshUser: async () => undefined,
  })
  function DisputeProbe() { return <p>분쟁 {useParams().disputeId}</p> }
  function renderOrder() {
    // 이탈 경고가 `useBlocker`를 쓰므로 위 renderAt처럼 데이터 라우터로 띄운다.
    const router = createMemoryRouter([
      { path: '/trade/:orderId/dispute', element: <DisputePage /> },
      { path: '/disputes/:disputeId', element: <DisputeProbe /> },
    ], { initialEntries: ['/trade/9107/dispute'] })
    return render(<StoreProvider><RouterProvider router={router} /></StoreProvider>)
  }

  it('구매자는 그 주문의 분쟁 상세로 곧장 간다', async () => {
    signedInAs(7)
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order('DISPUTED'))
    const find = vi.spyOn(workspace, 'findOrderDispute').mockResolvedValue(88)
    renderOrder()
    expect(await screen.findByText('분쟁 88')).toBeInTheDocument()
    expect(find).toHaveBeenCalledWith(expect.any(String), 9107)
    expect(screen.queryByText('문제 신고를 접수할 수 없어요.')).not.toBeInTheDocument()
  })

  it('접수할 수 없는 상태의 주문은 문제 신고 화면의 말로 막는다', async () => {
    signedInAs(7)
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order('CANCELLED'))
    vi.spyOn(workspace, 'findOrderDispute').mockResolvedValue(null)
    renderOrder()
    expect(await screen.findByText('문제 신고를 접수할 수 없어요.')).toBeInTheDocument()
    expect(screen.getByText('현재 주문 상태에서는 문제 신고를 접수할 수 없습니다.')).toBeInTheDocument()
  })

  it('판정이 끝난 주문도 분쟁을 찾으면 그리로 간다', async () => {
    signedInAs(7)
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order('REFUNDED'))
    vi.spyOn(workspace, 'findOrderDispute').mockResolvedValue(88)
    renderOrder()
    expect(await screen.findByText('분쟁 88')).toBeInTheDocument()
  })

  it('분쟁을 못 찾은 판매자에게는 오류 대신 알림함으로 가는 안내를 보인다', async () => {
    signedInAs(8)
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order('DISPUTED'))
    vi.spyOn(workspace, 'findOrderDispute').mockResolvedValue(null)
    renderOrder()
    expect(await screen.findByText('이미 접수된 분쟁이 있어요.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '알림에서 분쟁 보기' })).toHaveAttribute('href', '/notifications')
    expect(screen.queryByText('문제 신고를 접수할 수 없어요.')).not.toBeInTheDocument()
  })

  it('목록 조회가 실패한 구매자에게는 분쟁 내역 링크를 보인다', async () => {
    signedInAs(7)
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order('DISPUTED'))
    vi.spyOn(workspace, 'findOrderDispute').mockRejectedValue(new Error('network'))
    renderOrder()
    expect(await screen.findByText('이미 접수된 분쟁이 있어요.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '분쟁 내역 보기' })).toHaveAttribute('href', '/my/disputes')
  })

  it('신고할 수 있는 주문은 분쟁을 찾지 않고 신고 양식을 연다', async () => {
    signedInAs(7)
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue({ ...order('PAID'), allowedActions: ['OPEN_DISPUTE'] })
    const find = vi.spyOn(workspace, 'findOrderDispute')
    renderOrder()
    expect(await screen.findByRole('button', { name: '이 사유로 문제 신고 접수하기' })).toBeInTheDocument()
    expect(find).not.toHaveBeenCalled()
  })
})

describe('DisputePage — 주문에 맞는 사유와 오류 자리', () => {
  afterEach(() => vi.restoreAllMocks())

  const listing = { id: 1, performanceId: 2, sessionId: 3, sessionStartsAt: '2026-10-11T18:00:00+09:00', seatGrade: 'R석', floor: 1, zone: 'A', rowNo: '3', entryNo: null, status: 'SOLD' }
  const order = (seat: Partial<NonNullable<Order['listing']>>): Order => ({
    id: 9107, listingId: 1, buyerId: 7, sellerId: 8, status: 'PAID', unitPrice: 0, quantity: 2, shippingFee: 0,
    totalAmount: 0, pointsUsed: 0, cardChargedAmount: 0, version: 3, allowedActions: ['OPEN_DISPUTE'],
    listing: { ...listing, seatType: 'RESERVED', seatNumbers: [11, 12], sellerAttestedAdjacent: true, ...seat },
  })
  function renderOrder() {
    vi.spyOn(auth, 'useAuth').mockReturnValue({
      token: 'token', loading: false, user: { id: 7 } as NonNullable<ReturnType<typeof auth.useAuth>['user']>,
      login: async () => undefined, signup: async () => undefined, logout: async () => undefined, refreshUser: async () => undefined,
    })
    const router = createMemoryRouter([{ path: '/trade/:orderId/dispute', element: <DisputePage /> }], { initialEntries: ['/trade/9107/dispute'] })
    return render(<StoreProvider><RouterProvider router={router} /></StoreProvider>)
  }

  // 허위 연석은 판매자가 연석을 보증한 지정석 2매 이상에만 성립한다(trade-api 동결된 연석 규칙). 그 밖에서 고르면
  // 설명·증빙을 다 적고 낸 뒤에야 422 ADJACENCY_NOT_APPLICABLE·ADJACENCY_NOT_ATTESTED로 거절된다.
  it.each([
    ['스탠딩', { seatType: 'STANDING' as const, seatNumbers: null }],
    ['연석을 보증하지 않은 매물', { sellerAttestedAdjacent: false }],
    ['한 장짜리 매물', { seatNumbers: [11] }],
  ])('%s에는 허위 연석 사유를 내놓지 않는다', async (_label, seat) => {
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order(seat))
    renderOrder()
    await screen.findByRole('button', { name: '이 사유로 문제 신고 접수하기' })
    expect(screen.queryByRole('radio', { name: /허위 연석/ })).not.toBeInTheDocument()
    expect(screen.getAllByRole('radio')).toHaveLength(5)
  })

  it('연석을 보증한 지정석 2매에는 허위 연석 사유가 있다', async () => {
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order({}))
    renderOrder()
    expect(await screen.findByRole('radio', { name: /허위 연석/ })).toBeInTheDocument()
  })

  it('증빙과 무관한 422는 첨부 칸이 아니라 접수 오류로 보인다', async () => {
    vi.spyOn(workspace, 'loadDisputeOrder').mockResolvedValue(order({}))
    vi.spyOn(workspace, 'createDispute').mockRejectedValue(new ApiError(422, 'ADJACENCY_NOT_ATTESTED', '판매자가 연석을 보증하지 않은 매물입니다.'))
    renderOrder()
    fireEvent.click(await screen.findByRole('radio', { name: /허위 연석/ }))
    fireEvent.change(screen.getByLabelText(/상세 내용 설명/), { target: { value: '좌석이 떨어져 있어요.' } })
    fireEvent.click(screen.getByRole('button', { name: '이 사유로 문제 신고 접수하기' }))
    const alert = await screen.findByText('판매자가 연석을 보증하지 않은 매물입니다.')
    expect(alert.closest('[role="alert"]')).toHaveTextContent('문제 신고를 접수하지 못했어요.')
  })
})

describe('findOrderDispute', () => {
  it('내 분쟁 목록을 넘겨 가며 그 주문의 분쟁 번호를 찾는다', async () => {
    const created = await workspace.createDispute('preview-dispute', '1', { version: 0, reason: 'OTHER', description: '기타' }, [])
    expect(await workspace.findOrderDispute('preview-dispute', created.orderId)).toBe(created.id)
    expect(await workspace.findOrderDispute('preview-dispute', 424242)).toBeNull()
  })
})
