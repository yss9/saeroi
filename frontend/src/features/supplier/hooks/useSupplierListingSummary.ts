import { useQuery } from '@tanstack/react-query'
import { getSupplierSummary, type SupplierListingSummary } from '../../marketplace/api/getListings.ts'
import { marketplaceKeys } from '../../marketplace/api/marketplaceKeys.ts'
import type { AppError } from '../../../utils/errors.ts'

const emptySummary: SupplierListingSummary = {
  onSale: 0, soldOut: 0, canceled: 0, unrecorded: 0, availableGram: 0,
}

export function useSupplierListingSummary(sellerId: number | undefined) {
  const query = useQuery<SupplierListingSummary, AppError>({
    queryKey: marketplaceKeys.list({ sellerId, summary: true }),
    queryFn: getSupplierSummary,
    enabled: sellerId !== undefined,
    staleTime: 5_000,
  })
  return { ...(query.data ?? emptySummary), isPending: query.data === undefined, error: query.error, refetch: query.refetch }
}
