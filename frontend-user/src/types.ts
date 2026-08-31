export interface LiveRoom {
  id: number
  title: string
  coverImage: string
  videoUrl: string
  status: number
  notice: string
  online?: number
}

export interface AuctionItem {
  id: number
  roomId: number
  name: string
  description: string
  images: string
  startPrice: number
  incrementAmount: number
  maxPrice: number | null
  durationMinutes: number
  delaySeconds: number
  currentPrice: number
  currentBidderId: number | null
  currentBidderName: string
  bidCount: number
  startTime: string | null
  plannedEndTime: string | null
  actualEndTime: string | null
  status: number
  depositRate: number
  depositAmount: number
  registrationCount: number
  registered: boolean
  registrationStatus: number | null
  redisVersion: number
}

export interface AuctionRegistration {
  registrationNo: string
  itemId: number
  userId: number
  depositRate: number
  depositAmount: number
  status: number
  registeredAt: string
}

export interface BidResult {
  itemId: number
  userId: number
  amount: number
  oldPrice: number
  oldBidderId: number | null
  bidCount: number
  actualEndTime: string
  delayed: boolean
  sold: boolean
  version: number
  duplicate: boolean
}

export interface Order {
  id: number
  itemId: number
  buyerId: number
  sellerId: number
  finalPrice: number
  depositAmount: number
  payableAmount: number
  status: number
  payDeadline: string | null
  protectUntil: string | null
  paidAt: string | null
  closedAt: string | null
  createdAt: string
  updatedAt: string
  version: number
}

export type PaymentSimulationMode = 'SUCCESS' | 'PROCESSING' | 'FAILED'

export interface PaymentResult {
  orderId: number
  payNo: string | null
  orderStatus: number
  paymentStatus: number | null
  amount: number
  payDeadline: string | null
  protectUntil: string | null
}

export const AuctionStatusMap: Record<number, { text: string; color: string }> = {
  1: { text: '报名中', color: 'blue' },
  2: { text: '竞拍中', color: 'processing' },
  3: { text: '已结束', color: 'warning' },
  4: { text: '已成交', color: 'success' },
  5: { text: '已取消', color: 'error' },
}
