import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, tradeApi, type LinkedAccount } from '../../api'
import SettlementAccountPanel from './SettlementAccountPanel'

vi.mock('../../config/runtime', () => ({ USE_MOCK_API: false }))

const verified: LinkedAccount = { id: 12, bankCode: '001', maskedAccountNo: '001617******8792', holderName: '기존 예금주', verified: true, verifiedAt: '2026-09-01T10:00:00+09:00', purpose: ['SETTLEMENT'] }
const pending: LinkedAccount = { id: 15, bankCode: '088', maskedAccountNo: '088201******4413', holderName: '조회 예금주', verified: false, verifiedAt: null, purpose: ['SETTLEMENT'] }

async function fillAccount(user: ReturnType<typeof userEvent.setup>) {
  await user.selectOptions(screen.getByLabelText('은행'), '088')
  await user.type(screen.getByLabelText('계좌번호'), '0882011234564413')
  await user.type(screen.getByLabelText('예금주명'), '입력 예금주')
}

function renderPanel(path = '/my/accounts') {
  return render(<MemoryRouter initialEntries={[path]}><SettlementAccountPanel token="access-token" /></MemoryRouter>)
}

afterEach(() => vi.restoreAllMocks())

describe('SettlementAccountPanel', () => {
  it('loads the fixed verified and pending account state', async () => {
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified, pending })
    renderPanel()

    expect(await screen.findByText('기존 예금주')).toBeInTheDocument()
    expect(screen.getByText('조회 예금주')).toBeInTheDocument()
    expect(screen.getByText(/기존 계좌 유지/)).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: '판매 등록하기' })).not.toBeInTheDocument()
  })

  it('keeps the verified account until the new account code succeeds', async () => {
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified, pending: null })
    const create = vi.spyOn(tradeApi, 'createLinkedAccount').mockResolvedValue(pending)
    const verify = vi.spyOn(tradeApi, 'verifyLinkedAccount').mockResolvedValue({ ...pending, verified: true, verifiedAt: '2026-09-03T11:00:00+09:00' })
    const user = userEvent.setup()
    renderPanel()
    await screen.findByText('기존 예금주')

    await user.click(screen.getByRole('button', { name: '정산 계좌 교체' }))
    await fillAccount(user)
    await user.click(screen.getByRole('button', { name: '1원 보내기' }))
    expect(create).toHaveBeenCalledWith('access-token', { bankCode: '088', accountNo: '0882011234564413', holderName: '입력 예금주' }, expect.any(String))
    expect(screen.getByText('기존 예금주')).toBeInTheDocument()
    expect(screen.getByText('조회 예금주')).toBeInTheDocument()

    await user.type(screen.getByLabelText('1원 인증 코드'), '7412')
    await user.click(screen.getByRole('button', { name: '계좌 인증 완료' }))
    expect(verify).toHaveBeenCalledWith('access-token', 15, '7412', expect.any(String))
    expect(screen.queryByText('기존 예금주')).not.toBeInTheDocument()
    expect(screen.getByText(/이제 매물을 등록할 수 있습니다/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '판매 등록하기' })).toHaveAttribute('href', '/sell')
  })

  it('returns to the sell flow after verification when entered from the sell prerequisites', async () => {
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified: null, pending })
    vi.spyOn(tradeApi, 'verifyLinkedAccount').mockResolvedValue({ ...pending, verified: true, verifiedAt: '2026-09-03T11:00:00+09:00' })
    const user = userEvent.setup()
    renderPanel('/my/accounts?from=sell')
    await screen.findByText('조회 예금주')
    expect(screen.queryByRole('link', { name: '판매 등록 계속하기' })).not.toBeInTheDocument()

    await user.type(screen.getByLabelText('1원 인증 코드'), '7412')
    await user.click(screen.getByRole('button', { name: '계좌 인증 완료' }))

    expect(await screen.findByRole('link', { name: '판매 등록 계속하기' })).toHaveAttribute('href', '/sell')
  })

  it('lists banks in 가나다 order by their Korean name and says unlisted banks are unsupported', async () => {
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified: null, pending: null })
    const user = userEvent.setup()
    renderPanel()
    await user.click(await screen.findByRole('button', { name: '정산 계좌 연결' }))

    const select = screen.getByLabelText('은행')
    const names = within(select).getAllByRole('option').slice(1).map((option) => option.textContent ?? '')
    const readAs = (name: string) => name.replace(/^[A-Z]+/, '')
    expect(names).toEqual([...names].sort((a, b) => readAs(a).localeCompare(readAs(b), 'ko')))
    // 교육용 금융망의 개인 데모 계좌가 001에 열리므로 남긴다.
    expect(names).toContain('한국은행')
    expect(select).toHaveAccessibleDescription('목록에 없는 은행은 아직 지원하지 않아요')
  })

  it('reuses the idempotency key while an unknown connection result is retried', async () => {
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified: null, pending: null })
    const create = vi.spyOn(tradeApi, 'createLinkedAccount')
      .mockRejectedValueOnce(new ApiError(503, 'PROVIDER_RESULT_UNKNOWN', 'unknown'))
      .mockResolvedValueOnce(pending)
    const user = userEvent.setup()
    renderPanel()
    await screen.findByText('인증된 정산 계좌가 없습니다')
    await user.click(screen.getByRole('button', { name: '정산 계좌 연결' }))
    await fillAccount(user)
    await user.click(screen.getByRole('button', { name: '1원 보내기' }))
    await user.click(screen.getByRole('button', { name: '같은 요청 다시 확인' }))

    expect(create).toHaveBeenCalledTimes(2)
    expect(create.mock.calls[0][2]).toBe(create.mock.calls[1][2])
    expect(screen.getByText('조회 예금주')).toBeInTheDocument()
  })

  it('keeps the pending code form after a wrong code', async () => {
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified, pending })
    vi.spyOn(tradeApi, 'verifyLinkedAccount').mockRejectedValue(new ApiError(422, 'AUTH_CODE_MISMATCH', 'failed'))
    const user = userEvent.setup()
    renderPanel()
    const pendingCard = (await screen.findByText('조회 예금주')).closest('div.grid') as HTMLElement
    await user.type(within(pendingCard).getByLabelText('1원 인증 코드'), '0000')
    await user.click(within(pendingCard).getByRole('button', { name: '계좌 인증 완료' }))

    expect(screen.getByRole('alert')).toHaveTextContent('일치하지 않습니다')
    expect(screen.getByText('기존 예금주')).toBeInTheDocument()
    expect(screen.getByLabelText('1원 인증 코드')).toBeInTheDocument()
  })

  it.each([
    ['ACCOUNT_AUTH_EXPIRED', 409, '10분이 지났어요'],
    ['RATE_LIMITED', 429, '5번 틀려'],
    ['ACCOUNT_AUTH_NOT_ISSUED', 409, '1원이 보내지지 않았어요'],
  ])('drops a dead code (%s) and resends 1원 to the same account in one tap', async (code, httpStatus, message) => {
    // 전에는 죽은 코드의 입력칸이 그대로 남고 연결 버튼은 숨어, 새로고침해도 같은 화면이었다.
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified, pending: null })
    const create = vi.spyOn(tradeApi, 'createLinkedAccount').mockResolvedValue(pending)
    vi.spyOn(tradeApi, 'verifyLinkedAccount').mockRejectedValue(new ApiError(httpStatus, code, 'failed'))
    const user = userEvent.setup()
    renderPanel()
    await user.click(await screen.findByRole('button', { name: '정산 계좌 교체' }))
    await fillAccount(user)
    await user.click(screen.getByRole('button', { name: '1원 보내기' }))
    await user.type(screen.getByLabelText('1원 인증 코드'), '0000')
    await user.click(screen.getByRole('button', { name: '계좌 인증 완료' }))

    expect(screen.getByRole('alert')).toHaveTextContent(message)
    expect(screen.queryByLabelText('1원 인증 코드')).not.toBeInTheDocument()
    expect(screen.getByText('기존 예금주')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '1원 다시 보내기' }))
    expect(create).toHaveBeenCalledTimes(2)
    expect(create.mock.calls[1][1]).toEqual(create.mock.calls[0][1])
    // 다시 보내기는 새 요청이다. 같은 키면 서버가 첫 응답을 재생할 뿐 1원이 나가지 않는다.
    expect(create.mock.calls[1][2]).not.toBe(create.mock.calls[0][2])
    expect(screen.getByLabelText('1원 인증 코드')).toBeInTheDocument()
  })

  it('opens the account form when a dead code was loaded from the server', async () => {
    // 새로고침 뒤에는 계좌번호 원문을 모른다(응답은 마스킹뿐). 다시 적을 칸을 바로 연다.
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified: null, pending })
    vi.spyOn(tradeApi, 'verifyLinkedAccount').mockRejectedValue(new ApiError(409, 'ACCOUNT_AUTH_EXPIRED', 'failed'))
    const user = userEvent.setup()
    renderPanel()
    await user.type(await screen.findByLabelText('1원 인증 코드'), '0000')
    await user.click(screen.getByRole('button', { name: '계좌 인증 완료' }))

    expect(screen.getByRole('alert')).toHaveTextContent('10분이 지났어요')
    expect(screen.queryByRole('button', { name: '1원 다시 보내기' })).not.toBeInTheDocument()
    expect(screen.getByLabelText('계좌번호')).toBeInTheDocument()
  })

  it('lets a seller with a pending code switch to another account', async () => {
    // 번호를 잘못 적어 남의 예금주가 떠도 10분 동안 연결 버튼이 숨어 고칠 수 없었다.
    vi.spyOn(tradeApi, 'linkedAccounts').mockResolvedValue({ verified: null, pending })
    const user = userEvent.setup()
    renderPanel()
    await screen.findByText('조회 예금주')

    await user.click(screen.getByRole('button', { name: '다른 계좌로 연결' }))
    expect(screen.getByLabelText('계좌번호')).toBeInTheDocument()
  })
})
