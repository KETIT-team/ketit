import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, tradeApi, type PaymentMethod } from '../../api'
import PaymentMethodsPage from './PaymentMethodsPage'

vi.mock('../../config/runtime', () => ({ USE_MOCK_API: false }))
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => ({ token: 'access-token' }) }))

const method: PaymentMethod = { id: 7, issuerCode: '41', cardType: '신용', maskedNumber: '100576******8096', alias: '신한 자동결제', status: 'ACTIVE', version: 3, revocation: 'NONE' }

async function renderLoaded() {
  vi.spyOn(tradeApi, 'paymentMethods').mockResolvedValue({ items: [method], nextCursor: null, hasNext: false })
  render(<PaymentMethodsPage />)
  return screen.findByText('신한 자동결제')
}

async function fillReplacement(user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText('카드번호'), '1234567890129913')
  await user.type(screen.getByLabelText('유효기간 연도'), '29')
  await user.type(screen.getByLabelText('유효기간 월'), '03')
  await user.type(screen.getByLabelText('카드 비밀번호 앞 2자리'), '34')
  await user.type(screen.getByLabelText('생년월일 또는 사업자등록번호'), '960101')
}

beforeEach(() => {
  // 폼이 지난 유효기간을 거절하므로 아래 카드(29/03·30/07)가 살아 있는 날로 고정한다.
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(new Date('2026-09-01T12:00:00+09:00'))
  vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
  vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified: null, pending: null })
})
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks() })

describe('PaymentMethodsPage API contract', () => {
  it('updates an alias with the version read from the list', async () => {
    const user = userEvent.setup()
    const update = vi.spyOn(tradeApi, 'updatePaymentMethod').mockResolvedValue({ ...method, alias: '공연 전용', version: 4 })
    const title = await renderLoaded()
    const card = title.closest('li') as HTMLElement
    await user.click(within(card).getByRole('button', { name: '별칭 수정' }))
    await user.clear(within(card).getByLabelText('카드 별칭'))
    await user.type(within(card).getByLabelText('카드 별칭'), '공연 전용')
    await user.click(within(card).getByRole('button', { name: '별칭 저장' }))

    expect(update).toHaveBeenCalledWith('access-token', 7, { version: 3, alias: '공연 전용' })
    expect(screen.getByText('공연 전용')).toBeInTheDocument()
  })

  it('reuses the same idempotency key when an unchanged replacement is retried', async () => {
    const user = userEvent.setup()
    const update = vi.spyOn(tradeApi, 'updatePaymentMethod')
      .mockRejectedValueOnce(new ApiError(503, 'PROVIDER_UNAVAILABLE', 'unavailable'))
      .mockResolvedValueOnce({ ...method, maskedNumber: '123456******9913', version: 4 })
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 교체' }))
    await fillReplacement(user)
    await user.click(screen.getByRole('button', { name: '카드 교체' }))
    await user.click(screen.getByRole('button', { name: '카드 교체' }))

    expect(update).toHaveBeenCalledTimes(2)
    expect(update.mock.calls[0][2]).toMatchObject({ version: 3, cardNumber: '1234567890129913' })
    expect(update.mock.calls[0][3]).toBe(update.mock.calls[1][3])
    expect(document.body).not.toHaveTextContent('1234567890129913')
  })

  it('blocks a card number that fails the checksum before calling the API', async () => {
    const user = userEvent.setup()
    const update = vi.spyOn(tradeApi, 'updatePaymentMethod')
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 교체' }))
    await user.type(screen.getByLabelText('카드번호'), '1234567890129911')
    await user.type(screen.getByLabelText('유효기간 연도'), '29')
    await user.type(screen.getByLabelText('유효기간 월'), '03')
    await user.type(screen.getByLabelText('카드 비밀번호 앞 2자리'), '34')
    await user.type(screen.getByLabelText('생년월일 또는 사업자등록번호'), '960101')
    await user.click(screen.getByRole('button', { name: '카드 교체' }))

    expect(screen.getByText(/카드번호가 올바르지 않아요/)).toBeInTheDocument()
    expect(update).not.toHaveBeenCalled()
  })

  it('blocks an expired card before calling the API', async () => {
    const user = userEvent.setup()
    const update = vi.spyOn(tradeApi, 'updatePaymentMethod')
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 교체' }))
    await user.type(screen.getByLabelText('카드번호'), '1234567890129913')
    await user.type(screen.getByLabelText('유효기간 연도'), '20')
    await user.type(screen.getByLabelText('유효기간 월'), '01')
    await user.type(screen.getByLabelText('카드 비밀번호 앞 2자리'), '34')
    await user.type(screen.getByLabelText('생년월일 또는 사업자등록번호'), '960101')
    await user.click(screen.getByRole('button', { name: '카드 교체' }))

    expect(screen.getByText('유효기간이 지난 카드입니다.')).toBeInTheDocument()
    expect(update).not.toHaveBeenCalled()
  })

  it('서버 거절은 제출 버튼 옆 폼 안에 뜨고 목록 재조회를 권하지 않는다', async () => {
    // 예전에는 화면 맨 위 배너에 떴다. 모바일에서 폼 아래 버튼을 누르면 화면 밖이라
    // 아무 반응이 없어 보였고, 배너에 달린 "다시 불러오기"는 등록 실패에 쓸모가 없다.
    const user = userEvent.setup()
    vi.spyOn(tradeApi, 'registerPaymentMethod')
      .mockRejectedValue(new ApiError(422, 'CARD_NOT_REGISTRABLE', 'nope'))
    await renderLoaded()
    await user.click(screen.getByRole('button', { name: '카드 등록' }))
    await user.type(screen.getByLabelText('카드 별칭'), '자동구매 카드')
    await user.type(screen.getByLabelText('카드번호'), '1234567890129913')
    await user.type(screen.getByLabelText('유효기간 연도'), '30')
    await user.type(screen.getByLabelText('유효기간 월'), '07')
    await user.type(screen.getByLabelText('카드 비밀번호 앞 2자리'), '12')
    await user.type(screen.getByLabelText('생년월일 또는 사업자등록번호'), '960101')
    await user.click(screen.getByRole('button', { name: '새 카드 등록' }))

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent(/카드사에서 등록을 거절했습니다/)
    expect(alert.closest('form')).not.toBeNull()
    expect(screen.queryByRole('button', { name: '다시 불러오기' })).not.toBeInTheDocument()
  })

  it('카드번호는 네 자리씩 끊어 보이고 요청에는 숫자만 실린다', async () => {
    const user = userEvent.setup()
    const update = vi.spyOn(tradeApi, 'updatePaymentMethod').mockResolvedValue({ ...method, version: 4 })
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 교체' }))
    await fillReplacement(user)

    // 사람이 읽는 값은 실물 카드와 같은 모양이다.
    expect(screen.getByLabelText('카드번호')).toHaveValue('1234 5678 9012 9913')
    // 생년월일은 가리지 않는다 — 6자리인지 10자리인지 눈으로 세야 한다.
    expect(screen.getByLabelText('생년월일 또는 사업자등록번호')).not.toHaveAttribute('type', 'password')
    // 카드 비밀번호는 계속 가린다.
    expect(screen.getByLabelText('카드 비밀번호 앞 2자리')).toHaveAttribute('type', 'password')

    await user.click(screen.getByRole('button', { name: '카드 교체' }))
    // 서버로 가는 값에는 공백이 없다(계약은 숫자 16자리다).
    expect(update.mock.calls[0][2]).toMatchObject({ cardNumber: '1234567890129913' })
  })

  it('shows PAYMENT_IN_PROGRESS without replacing the safe card snapshot', async () => {
    const user = userEvent.setup()
    vi.spyOn(tradeApi, 'updatePaymentMethod').mockRejectedValue(new ApiError(409, 'PAYMENT_IN_PROGRESS', 'blocked'))
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 교체' }))
    await fillReplacement(user)
    await user.click(screen.getByRole('button', { name: '카드 교체' }))

    expect(screen.getByRole('alert')).toHaveTextContent('진행 중인 결제')
    expect(screen.getByText(/•••• 8096/)).toBeInTheDocument()
  })

  it('uses version and a stable key for revocation, then refetches automatic purchases', async () => {
    const user = userEvent.setup()
    const remove = vi.spyOn(tradeApi, 'removePaymentMethod').mockResolvedValue({ ...method, status: 'ACTIVE', revocation: 'DEFERRED', version: 4, terminatedAgentIds: [11], deferredAgentIds: [12] })
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 해지' }))
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: '카드 해지' }))

    expect(remove).toHaveBeenCalledWith('access-token', 7, 3, expect.any(String))
    expect(tradeApi.automaticPurchases).toHaveBeenCalledWith('access-token')
    expect(screen.getByRole('status')).toHaveTextContent('해지가 보류됐습니다')
    expect(screen.getByText('해지 보류')).toBeInTheDocument()
  })

  it('tells a failed registration apart from a completed revocation', async () => {
    const failed: PaymentMethod = { id: 9, issuerCode: '41', cardType: null, maskedNumber: '557042******3412', alias: '등록 시도', status: 'REVOKED', version: 0, revocation: 'NONE' }
    const revoked: PaymentMethod = { id: 8, issuerCode: '11', cardType: '체크', maskedNumber: '552003******1177', alias: '해지한 카드', status: 'REVOKED', version: 2, revocation: 'COMPLETED' }
    vi.spyOn(tradeApi, 'paymentMethods').mockResolvedValue({ items: [failed, revoked], nextCursor: null, hasNext: false })
    render(<PaymentMethodsPage />)

    const failedCard = (await screen.findByText('등록 시도')).closest('li') as HTMLElement
    expect(within(failedCard).getByText('등록 실패')).toBeInTheDocument()
    expect(within(failedCard).queryByText('해지 완료')).not.toBeInTheDocument()
    expect(within(failedCard).getByText(/카드사가 등록을 거절해/)).toBeInTheDocument()

    const revokedCard = screen.getByText('해지한 카드').closest('li') as HTMLElement
    expect(within(revokedCard).getByText('해지 완료')).toBeInTheDocument()
  })

  it('카드 자동완성을 막지 않고, 유효기간은 카드 표기처럼 월 다음 연이다', async () => {
    const user = userEvent.setup()
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 교체' }))

    const form = screen.getByLabelText('카드번호').closest('form') as HTMLFormElement
    expect(form).not.toHaveAttribute('autocomplete', 'off')
    expect(screen.getByLabelText('카드번호')).toHaveAttribute('autocomplete', 'cc-number')
    expect(screen.getByLabelText('카드번호')).toHaveAttribute('name', 'cc-number')
    const month = screen.getByLabelText('유효기간 월')
    const year = screen.getByLabelText('유효기간 연도')
    expect(month).toHaveAttribute('autocomplete', 'cc-exp-month')
    expect(year).toHaveAttribute('autocomplete', 'cc-exp-year')
    expect(month.compareDocumentPosition(year) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    // 카드사 인증에만 쓰는 값은 브라우저가 기억하지 않게 둔다.
    expect(screen.getByLabelText('카드 비밀번호 앞 2자리')).toHaveAttribute('autocomplete', 'off')
    expect(screen.getByLabelText('생년월일 또는 사업자등록번호')).toHaveAttribute('autocomplete', 'off')
  })

  it('자동완성이 연도를 네 자리로 채워도 뒤 두 자리로 보낸다', async () => {
    const user = userEvent.setup()
    const update = vi.spyOn(tradeApi, 'updatePaymentMethod').mockResolvedValue({ ...method, maskedNumber: '123456******9913', version: 4 })
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 교체' }))
    await user.type(screen.getByLabelText('카드번호'), '1234567890129913')
    await user.type(screen.getByLabelText('유효기간 월'), '03')
    // 자동완성은 한 번에 값을 넣는다 — 한 글자씩 치는 것이 아니라 붙여넣기와 같다.
    await user.click(screen.getByLabelText('유효기간 연도'))
    await user.paste('2029')
    expect(screen.getByLabelText('유효기간 연도')).toHaveValue('29')
    await user.type(screen.getByLabelText('카드 비밀번호 앞 2자리'), '34')
    await user.type(screen.getByLabelText('생년월일 또는 사업자등록번호'), '960101')
    await user.click(screen.getByRole('button', { name: '카드 교체' }))

    expect(update.mock.calls[0][2]).toMatchObject({ cardExpirationYear: '29', cardExpirationMonth: '03' })
  })

  it('별칭 검증 오류는 별칭 칸 밑에 뜨고 목록 재조회를 권하지 않는다', async () => {
    const user = userEvent.setup()
    const update = vi.spyOn(tradeApi, 'updatePaymentMethod')
    const title = await renderLoaded()
    const card = title.closest('li') as HTMLElement
    await user.click(within(card).getByRole('button', { name: '별칭 수정' }))
    await user.clear(within(card).getByLabelText('카드 별칭'))
    await user.click(within(card).getByRole('button', { name: '별칭 저장' }))

    expect(within(card).getByLabelText('카드 별칭')).toHaveAttribute('aria-invalid', 'true')
    expect(within(card).getByRole('alert')).toHaveTextContent('별칭을 1~30자로 입력해주세요.')
    expect(screen.queryByRole('button', { name: '다시 불러오기' })).not.toBeInTheDocument()
    expect(update).not.toHaveBeenCalled()
  })

  it('해지 확인의 마지막 버튼은 경고색이다', async () => {
    const user = userEvent.setup()
    const title = await renderLoaded()
    await user.click(within(title.closest('li') as HTMLElement).getByRole('button', { name: '카드 해지' }))
    expect(within(screen.getByRole('dialog')).getByRole('button', { name: '카드 해지' })).toHaveClass('text-red-800')
  })
})
