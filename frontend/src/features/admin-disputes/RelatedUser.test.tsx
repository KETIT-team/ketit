import { render, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { createAdminPreview } from './preview'
import RelatedUser from './RelatedUser'

it('회원 평점을 숫자와 별로 보여 주고 Encore Vibe는 그리지 않는다', async () => {
  render(<RelatedUser api={createAdminPreview().api} token="t" id={4021} title="구매자" />)
  expect(await screen.findByRole('img', { name: '5점 만점에 4.5점' })).toBeInTheDocument()
  expect(screen.getByText('4.5')).toBeInTheDocument(); expect(screen.queryByText(/Vibe/)).not.toBeInTheDocument()
})

it('판매 상태와 정지 기한을 원문 값이 아니라 읽을 수 있는 말로 보여 준다', async () => {
  const preview = createAdminPreview()
  const user = preview.api.user
  vi.spyOn(preview.api, 'user').mockImplementation(async (token, id) => ({
    ...await user(token, id), sellerStatus: 'TEMPORARILY_SUSPENDED', sellSuspendedUntil: '2026-12-25T18:00:00+09:00',
  }))
  render(<RelatedUser api={preview.api} token="t" id={3110} title="판매자" />)
  expect(await screen.findByText('일시 판매 정지')).toBeInTheDocument()
  expect(screen.getByText('2026. 12. 25. 오후 6:00까지')).toBeInTheDocument()
  expect(screen.queryByText(/TEMPORARILY_SUSPENDED|T18:00/)).not.toBeInTheDocument()
})

it('판매 가능한 회원은 정지 칸에 없음을 보여 준다', async () => {
  render(<RelatedUser api={createAdminPreview().api} token="t" id={3110} title="판매자" />)
  expect(await screen.findByText('판매 가능')).toBeInTheDocument()
  expect(screen.queryByText('ACTIVE')).not.toBeInTheDocument()
})

it('영구 정지 회원은 정지 칸에 없음이 아니라 기한 없음을 보여 준다', async () => {
  // 영구 정지는 기한이 NULL이다. 그대로 `없음`이라 쓰면 정지가 없다는 뜻으로 읽힌다.
  const preview = createAdminPreview()
  const user = preview.api.user
  vi.spyOn(preview.api, 'user').mockImplementation(async (token, id) => ({ ...await user(token, id), sellerStatus: 'PERMANENTLY_SUSPENDED', sellSuspendedUntil: null }))
  render(<RelatedUser api={preview.api} token="t" id={3110} title="판매자" />)
  expect(await screen.findByText('영구 판매 정지')).toBeInTheDocument()
  expect(screen.getByText('기한 없음')).toBeInTheDocument()
})
