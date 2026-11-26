import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, renderHook, waitFor } from '@testing-library/react'
import type { ReactNode } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { useSupplierListingSummary } from './useSupplierListingSummary.ts'

const api = vi.hoisted(() => ({ getListings: vi.fn(), getSupplierSummary: vi.fn() }))
vi.mock('../../marketplace/api/getListings.ts', () => api)
afterEach(cleanup)

describe('판매 관리 집계의 페이지 경계', () => {
  it.each([0, 99, 100, 101, 1000, 10000, 100000])('%i개 판매글의 잔량과 미기록 수가 일치한다', async size => {
    // 반환 순서의 101번째 글부터 미기록이다. 모두 동일한 판매자의 판매 중인 글이다.
    const rows = Array.from({ length: size }, (_, index) => ({
      listingId: index + 1,
      chainListingId: index < 100 ? index + 1 : null,
      availableQuantity: 1000 + (index % 7),
    }))
    const expected = {
      onSale: size, soldOut: 0, canceled: 0,
      unrecorded: Math.max(0, size - 100),
      availableGram: rows.reduce((sum, row) => sum + row.availableQuantity, 0),
    }
    api.getListings.mockImplementation(async ({ status, size: requested }: { status: string; size: number }) => {
      const content = status === 'ON_SALE' ? rows : []
      const limit = Math.min(requested, 100) // ListingSearchCondition.sizeOrDefault
      return { content: content.slice(0, limit), totalElements: content.length }
    })
    api.getSupplierSummary.mockResolvedValue(expected)
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>
    const { result } = renderHook(() => useSupplierListingSummary(9), { wrapper })
    await waitFor(() => expect(result.current.isPending).toBe(false))
    console.info(['SAE003', size, result.current.onSale, expected.availableGram, result.current.availableGram,
      expected.unrecorded, result.current.unrecorded, api.getListings.mock.calls.length, api.getSupplierSummary.mock.calls.length].join(','))
    api.getListings.mockClear()
    api.getSupplierSummary.mockClear()
    expect(result.current).toMatchObject(expected)
  })
})
