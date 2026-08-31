import type { AuctionItem } from '../../types'

export interface AuctionActionInput {
  status: number
  registered: boolean
  depositAmount: number
}

export interface AuctionAction {
  label: string
  action: 'register' | 'registered' | 'bid'
  disabled: boolean
}

const currency = (amount: number) => Number(amount.toFixed(2)).toString()

export const calculateDeposit = (startPrice: number, depositRate: number) =>
  Math.round((startPrice * depositRate + Number.EPSILON) * 100) / 100

export const shouldApplyRedisVersion = (currentVersion: number, incomingVersion: number) =>
  incomingVersion >= currentVersion

export const stompConnectHeaders = (token: string | null): Record<string, string> =>
  token ? { Authorization: `Bearer ${token}` } : {}

export function mergeCommonAuctionSnapshot(
  current: AuctionItem,
  incoming: AuctionItem,
): AuctionItem {
  const commonFields: AuctionItem = {
    ...current,
    roomId: incoming.roomId,
    name: incoming.name,
    description: incoming.description,
    images: incoming.images,
    startPrice: incoming.startPrice,
    incrementAmount: incoming.incrementAmount,
    maxPrice: incoming.maxPrice,
    durationMinutes: incoming.durationMinutes,
    delaySeconds: incoming.delaySeconds,
    depositRate: incoming.depositRate,
    depositAmount: incoming.depositAmount,
    registrationCount: incoming.registrationCount,
  }

  if (!shouldApplyRedisVersion(current.redisVersion, incoming.redisVersion)) {
    return commonFields
  }

  return {
    ...commonFields,
    currentPrice: incoming.currentPrice,
    currentBidderId: incoming.currentBidderId,
    currentBidderName: bidderDisplayName(
      current.currentBidderId,
      current.currentBidderName,
      incoming.currentBidderId,
      incoming.currentBidderName,
    ),
    bidCount: incoming.bidCount,
    startTime: incoming.startTime,
    plannedEndTime: incoming.plannedEndTime,
    actualEndTime: incoming.actualEndTime,
    status: incoming.status,
    redisVersion: incoming.redisVersion,
  }
}

export function mergePersonalAuctionDetail(
  current: AuctionItem,
  incoming: AuctionItem,
): AuctionItem {
  return {
    ...mergeCommonAuctionSnapshot(current, incoming),
    registered: incoming.registered,
    registrationStatus: incoming.registrationStatus,
  }
}

export function bidderDisplayName(
  currentBidderId: number | null,
  currentName: string | null | undefined,
  incomingBidderId: number | null,
  incomingName: string | null | undefined,
) {
  const providedName = incomingName?.trim()
  if (providedName) return providedName
  if (incomingBidderId !== null && incomingBidderId === currentBidderId && currentName) {
    return currentName
  }
  return incomingBidderId === null ? '' : `竞买人 #${incomingBidderId}`
}

export function auctionAction(input: AuctionActionInput): AuctionAction {
  if (input.status === 1) {
    if (input.registered) {
      return {
        label: `已报名 · ¥${currency(input.depositAmount)} 保证金冻结中`,
        action: 'registered',
        disabled: true,
      }
    }
    return {
      label: `支付 ¥${currency(input.depositAmount)} 保证金并报名`,
      action: 'register',
      disabled: false,
    }
  }

  return {
    label: input.registered ? '立即出价' : '未报名，无法出价',
    action: 'bid',
    disabled: !input.registered,
  }
}

export class BidRequestTracker {
  private requestId: string | undefined
  private readonly createId: () => string

  constructor(createId: () => string = () => crypto.randomUUID()) {
    this.createId = createId
  }

  current() {
    if (!this.requestId) this.requestId = this.createId()
    return this.requestId
  }

  settle() {
    this.requestId = undefined
  }
}
