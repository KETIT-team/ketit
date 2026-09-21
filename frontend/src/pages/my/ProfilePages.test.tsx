import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Link, MemoryRouter, Route, Routes } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../../api/client'
import type { PublicProfile, ViolationPage } from '../../api/profiles'
import { createPreviewProfiles, profileWorkspace } from '../../features/profile/workspace'
import MyHomePage from './MyHomePage'
import ProfileEditPage from './ProfileEditPage'
import MyViolationsPage from './MyViolationsPage'
import PublicProfilePage from '../PublicProfilePage'

beforeEach(() => { vi.restoreAllMocks(); Object.assign(profileWorkspace, createPreviewProfiles()) })
function renderAt(path = '/my/profile') {
  return render(<MemoryRouter initialEntries={[path]}><Link to="/users/734">다른 판매자</Link><Routes>
    <Route path="/my" element={<MyHomePage />} /><Route path="/my/profile" element={<ProfileEditPage />} />
    <Route path="/users/:userId" element={<PublicProfilePage />} /><Route path="/users/:userId/reviews" element={<PublicProfilePage />} />
    <Route path="/my/violations" element={<MyViolationsPage />} />
  </Routes></MemoryRouter>)
}
async function enterNickname(name: string) {
  const user = userEvent.setup()
  const input = await screen.findByLabelText('닉네임')
  await user.clear(input); await user.type(input, name)
  return user
}
describe('own profile editing', () => {
  it('uses keyboard submission and persists only nickname with the current version', async () => {
    const update = vi.spyOn(profileWorkspace, 'updateMe')
    renderAt()
    const user = await enterNickname('새닉네임')
    await user.keyboard('{Enter}')
    expect(await screen.findByText('닉네임을 저장했습니다.')).toBeInTheDocument()
    expect(update).toHaveBeenCalledWith('preview-profile', { nickname: '새닉네임', version: 0 })
    expect((await profileWorkspace.me('preview')).nickname).toBe('새닉네임')
    expect(screen.getByLabelText('이메일')).toHaveAttribute('readonly')
    expect(screen.getByRole('button', { name: '인증 코드 받기' })).toBeInTheDocument()
    expect(document.querySelector('form form')).toBeNull()
    expect(screen.queryByRole('button', { name: /PASS|사진/ })).not.toBeInTheDocument()
    await user.clear(screen.getByLabelText('닉네임')); await user.type(screen.getByLabelText('닉네임'), '다음닉네임{Enter}')
    await waitFor(() => expect(update).toHaveBeenLastCalledWith('preview-profile', { nickname: '다음닉네임', version: 1 }))
  })
  it('prevents duplicate submissions while saving', async () => {
    const update = vi.spyOn(profileWorkspace, 'updateMe').mockImplementation(() => new Promise(() => {}))
    renderAt(); const user = await enterNickname('변경')
    await user.keyboard('{Enter}{Enter}')
    expect(update).toHaveBeenCalledTimes(1)
    expect(screen.getByRole('button', { name: '닉네임 저장' })).toBeDisabled()
  })
  it('requires a fresh version after conflict instead of retrying an old PATCH', async () => {
    const update = vi.spyOn(profileWorkspace, 'updateMe').mockRejectedValueOnce(new ApiError(409, 'VERSION_CONFLICT', '충돌'))
    renderAt(); const user = await enterNickname('변경')
    await user.keyboard('{Enter}')
    expect(await screen.findByRole('alert')).toHaveTextContent('최신 내용을 다시 불러와주세요')
    expect(screen.getByRole('button', { name: '닉네임 저장' })).toBeDisabled()
    const latest = { ...await profileWorkspace.me('preview'), nickname: '다른창수정', version: 4 }
    vi.spyOn(profileWorkspace, 'me').mockResolvedValue(latest)
    await user.click(screen.getByRole('button', { name: '최신 정보로 다시 시작' }))
    expect(await screen.findByLabelText('닉네임')).toHaveValue('다른창수정')
    expect(update).toHaveBeenCalledTimes(1)
    await user.clear(screen.getByLabelText('닉네임')); await user.type(screen.getByLabelText('닉네임'), '재수정{Enter}')
    await waitFor(() => expect(update).toHaveBeenLastCalledWith('preview-profile', { nickname: '재수정', version: 4 }))
  })
  it('allows correction after a duplicate nickname error', async () => {
    renderAt(); const user = await enterNickname('다른판매자'); await user.keyboard('{Enter}')
    expect(await screen.findByRole('alert')).toHaveTextContent('이미 사용 중')
    expect(screen.getByLabelText('닉네임')).toHaveAttribute('aria-invalid', 'true')
    await user.clear(screen.getByLabelText('닉네임')); await user.type(screen.getByLabelText('닉네임'), '고유닉네임{Enter}')
    expect(await screen.findByText('닉네임을 저장했습니다.')).toBeInTheDocument()
  })
  it('rejects empty and overlong nicknames without a request', async () => {
    const update = vi.spyOn(profileWorkspace, 'updateMe')
    renderAt(); const user = userEvent.setup(); const input = await screen.findByLabelText('닉네임')
    await user.clear(input); await user.click(screen.getByRole('button', { name: '닉네임 저장' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('1~30자')
    await user.type(input, '가'.repeat(31)); await user.keyboard('{Enter}')
    expect(update).not.toHaveBeenCalled()
  })
  it.each([401, 403])('hides private form data on a %s save response', async status => {
    vi.spyOn(profileWorkspace, 'updateMe').mockRejectedValue(new ApiError(status, status === 401 ? 'UNAUTHENTICATED' : 'FORBIDDEN', '실패'))
    renderAt(); const user = await enterNickname('변경'); await user.keyboard('{Enter}')
    await screen.findByRole('alert')
    expect(screen.queryByDisplayValue('preview@example.com')).not.toBeInTheDocument()
    expect(screen.queryByLabelText('닉네임')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '인증 코드 받기' })).not.toBeInTheDocument()
  })
  it('locks an uncertain network write until profile reload', async () => {
    vi.spyOn(profileWorkspace, 'updateMe').mockRejectedValue(new ApiError(0, 'NETWORK_ERROR', '실패'))
    renderAt(); const user = await enterNickname('변경'); await user.keyboard('{Enter}')
    expect(await screen.findByRole('alert')).toHaveTextContent('서버에 연결할 수 없습니다')
    expect(screen.getByRole('button', { name: '닉네임 저장' })).toBeDisabled()
  })
})
describe('profile read and privacy', () => {
  it.each([true, false])('keeps contact data and verification state out of the home DOM (verified: %s)', async phoneVerified => {
    const own = await profileWorkspace.me('preview')
    vi.spyOn(profileWorkspace, 'me').mockResolvedValue({ ...own, email: 'private@example.com', phoneNumber: '01012345678', phoneVerified })
    const { container } = renderAt('/my')
    await screen.findByText(own.nickname)
    expect(container.innerHTML).not.toMatch(/private@example.com|01012345678|휴대전화|인증 완료|미인증/)
    expect(screen.getByRole('img', { name: '기본 프로필 이미지' })).toBeInTheDocument()
    expect(screen.getByText('보유 포인트: 70,000P')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('link', { name: '프로필 관리' }))
    expect(await screen.findByLabelText('이메일')).toHaveValue('private@example.com')
    expect(screen.getByLabelText('휴대전화')).toHaveValue('01012345678')
  })
  it('renders public server scores and status without requesting own profile or sanctions', async () => {
    const me = vi.spyOn(profileWorkspace, 'me'); const violations = vi.spyOn(profileWorkspace, 'violations')
    vi.spyOn(profileWorkspace, 'publicProfile').mockResolvedValue({ id: 734, nickname: '공개판매자', reviewScore: 0, encoreVibeScore: 9, sellerStatus: 'PERMANENTLY_SUSPENDED', sellerCancelledOrderCount: 7, email: 'secret@example.com', phoneNumber: '01012345678', pointBalance: 9999 } as PublicProfile)
    renderAt('/users/734')
    await screen.findByText('공개판매자')
    expect(screen.getByText('0 / 5')).toBeInTheDocument(); expect(screen.getByText('영구 판매 정지')).toBeInTheDocument()
    expect(screen.getByRole('meter')).toHaveAttribute('value', '9')
    expect(document.body.innerHTML).not.toMatch(/secret@example.com|01012345678|9999/)
    expect(me).not.toHaveBeenCalled(); expect(violations).not.toHaveBeenCalled()
  })
  it('ignores stale responses after navigating to another seller', async () => {
    let resolve!: (value: PublicProfile) => void
    vi.spyOn(profileWorkspace, 'publicProfile').mockImplementationOnce(() => new Promise(done => { resolve = done })).mockResolvedValueOnce({ id: 734, nickname: '다음판매자', reviewScore: null, encoreVibeScore: 50, sellerStatus: 'ACTIVE', sellerCancelledOrderCount: 0 })
    renderAt('/users/733'); await waitFor(() => expect(resolve).toBeDefined())
    await userEvent.click(screen.getByRole('link', { name: '다른 판매자' })); await screen.findByText('다음판매자')
    await act(async () => resolve({ id: 733, nickname: '이전판매자', reviewScore: 5, encoreVibeScore: 80, sellerStatus: 'ACTIVE', sellerCancelledOrderCount: 0 }))
    expect(screen.queryByText('이전판매자')).not.toBeInTheDocument()
  })
  it.each(['bad', '0', '999'])('shows a not-found state for %s', async id => {
    renderAt(`/users/${id}`); expect(await screen.findByRole('alert')).toHaveTextContent('프로필을 찾을 수 없습니다')
  })
  it.each([401, 403, 500])('shows own-profile error %s without placeholder private information', async status => {
    vi.spyOn(profileWorkspace, 'me').mockRejectedValue(new ApiError(status, status === 401 ? 'UNAUTHENTICATED' : 'FORBIDDEN', '실패'))
    renderAt('/my'); await screen.findByRole('alert')
    expect(screen.queryByText('preview@example.com')).not.toBeInTheDocument()
    if (status === 401) expect(screen.getByRole('link', { name: '다시 로그인' })).toHaveAttribute('href', '/login')
  })
  it('keeps the server suspension status even when its expiry is past', async () => {
    const own = await profileWorkspace.me('preview')
    vi.spyOn(profileWorkspace, 'me').mockResolvedValue({ ...own, sellerStatus: 'TEMPORARILY_SUSPENDED', sellSuspendedUntil: '2020-01-01T00:00:00Z', reactivationPendingListingCount: 2 })
    renderAt('/my'); expect(await screen.findByText('일시 판매 정지')).toBeInTheDocument()
    expect(screen.getByText(/다시 활성화할 매물이 2개/)).toBeInTheDocument()
  })
  it('loads actual reviews inside the public profile', async () => {
    renderAt('/users/734')
    expect(await screen.findByText('아직 받은 리뷰가 없습니다.')).toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: '리뷰 페이지' })).toBeInTheDocument()
    expect(screen.queryByText('판매자 리뷰 목록은 준비 중입니다.')).not.toBeInTheDocument()
  })
})
describe('own violations', () => {
  it('derives the owner id from /me and handles an empty list', async () => {
    const violations = vi.spyOn(profileWorkspace, 'violations')
    renderAt('/my/violations'); expect(await screen.findByText('판매 제재 이력이 없습니다.')).toBeInTheDocument()
    expect(violations).toHaveBeenCalledWith('preview-profile', 4021)
  })
  it('paginates without duplicating rows and clears them after permission loss', async () => {
    const item = { id: 3, type: 'FALSE_ADJACENCY' as const, sequenceNo: 3, disputeId: 99, resolvedBy: 2, suspendedUntil: null, createdAt: '2026-09-03T00:00:00Z' }
    const first: ViolationPage = { items: [item], nextCursor: 'page2', hasNext: true, sellerStatus: 'PERMANENTLY_SUSPENDED', sellSuspendedUntil: null }
    const violations = vi.spyOn(profileWorkspace, 'violations').mockResolvedValueOnce(first).mockResolvedValueOnce({ ...first, nextCursor: 'page3', items: [item, { ...item, id: 2, sequenceNo: 2 }] }).mockRejectedValueOnce(new ApiError(403, 'FORBIDDEN', '권한 없음'))
    renderAt('/my/violations'); await screen.findByText('3차 · 허위 연석 정보')
    await userEvent.click(screen.getByRole('button', { name: '이력 더 보기' })); await screen.findByText('2차 · 허위 연석 정보')
    expect(screen.getAllByRole('article')).toHaveLength(2)
    expect(violations).toHaveBeenLastCalledWith('preview-profile', 4021, 'page2')
    await userEvent.click(screen.getByRole('button', { name: '이력 더 보기' })); await screen.findByRole('alert')
    expect(screen.queryAllByRole('article')).toHaveLength(0)
  })
})
