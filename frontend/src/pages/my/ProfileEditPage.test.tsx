import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { AuthProvider } from '../../auth/AuthProvider'
import { profileWorkspace } from '../../features/profile/workspace'
import ProfileEditPage from './ProfileEditPage'

/**
 * 목업 모드(테스트 기본값)의 CHANGE 인증 흐름만 본다.
 * 발급 직후 화면이 다시 로딩으로 넘어가 코드가 사라지는 회귀를 잡는 것이 목적이다.
 */
describe('ProfileEditPage 휴대전화 인증', () => {
  it('발급한 코드를 화면에 유지한 채 인증까지 마친다', async () => {
    const user = userEvent.setup()
    render(<MemoryRouter><ProfileEditPage /></MemoryRouter>)

    await user.type(await screen.findByLabelText('휴대전화번호'), '01012345678')
    await user.type(screen.getByLabelText('현재 비밀번호'), 'preview-pw')
    await user.click(screen.getByRole('button', { name: '인증 코드 받기' }))

    expect(await screen.findByText('GETIT 482913')).toBeInTheDocument()
    expect(screen.getByText('1666-3538로 아래 내용을 그대로 보내주세요.')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '인증 확인' }))

    expect(await screen.findByText('휴대전화 인증이 완료되었습니다.')).toBeInTheDocument()
  })

  it('인증 뒤 프로필을 다시 불러와도 완료 안내와 입력 중인 닉네임을 지킨다', async () => {
    const user = userEvent.setup()
    const load = profileWorkspace.me
    const me = vi.spyOn(profileWorkspace, 'me')
    render(<AuthProvider><MemoryRouter><ProfileEditPage /></MemoryRouter></AuthProvider>)

    const nickname = await screen.findByLabelText('닉네임')
    // 실제 서버처럼 재조회 응답이 한 박자 늦게 온다. 그 사이 화면이 비면 폼이 다시 마운트된다.
    me.mockImplementation(async token => { await new Promise(resolve => setTimeout(resolve, 30)); return load(token) })
    await user.clear(nickname)
    await user.type(nickname, '바꾸는중')
    await user.type(screen.getByLabelText('휴대전화번호'), '01012345678')
    await user.type(screen.getByLabelText('현재 비밀번호'), 'preview-pw')
    await user.click(screen.getByRole('button', { name: '인증 코드 받기' }))
    await user.click(await screen.findByRole('button', { name: '인증 확인' }))

    await waitFor(() => expect(me).toHaveBeenCalledTimes(2))
    // 재조회 응답이 화면에 반영될 때까지 기다린 뒤 본다.
    await act(async () => { await me.mock.results[1].value })
    expect(await screen.findByText('휴대전화 인증이 완료되었습니다.')).toBeInTheDocument()
    expect(screen.getByLabelText('닉네임')).toHaveValue('바꾸는중')
    me.mockRestore()
  })
})
