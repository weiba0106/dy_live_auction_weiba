import { describe, expect, it } from 'vitest'
import {
  BidRequestTracker,
  auctionAction,
  bidderDisplayName,
  calculateDeposit,
  mergeCommonAuctionSnapshot,
  mergePersonalAuctionDetail,
  shouldApplyRedisVersion,
  stompConnectHeaders,
} from './model'
import type { AuctionItem } from '../../types'

const auction = (overrides: Partial<AuctionItem> = {}): AuctionItem => ({
  id: 7,
  roomId: 2,
  name: '测试竞品',
  description: '',
  images: '[]',
  startPrice: 800,
  incrementAmount: 20,
  maxPrice: null,
  durationMinutes: 10,
  delaySeconds: 30,
  currentPrice: 900,
  currentBidderId: 11,
  currentBidderName: '竞买人 #11',
  bidCount: 5,
  startTime: '2026-07-28T12:00:00',
  plannedEndTime: '2026-07-28T12:10:00',
  actualEndTime: '2026-07-28T12:10:00',
  status: 2,
  depositRate: 0.1,
  depositAmount: 80,
  registrationCount: 3,
  registered: false,
  registrationStatus: null,
  redisVersion: 10,
  ...overrides,
})

describe('auction view model', () => {
  it('rounds an 80 yuan deposit from an 800 yuan start price', () => {
    expect(calculateDeposit(800, 0.1)).toBe(80)
  })

  it('rounds the deposit to currency precision', () => {
    expect(calculateDeposit(10.05, 0.1)).toBe(1.01)
  })

  it('offers registration before the auction starts', () => {
    expect(auctionAction({
      status: 1,
      registered: false,
      depositAmount: 80,
    })).toEqual({
      label: '支付 ¥80 保证金并报名',
      action: 'register',
      disabled: false,
    })
  })

  it('shows the frozen guarantee after registration', () => {
    expect(auctionAction({
      status: 1,
      registered: true,
      depositAmount: 80,
    })).toEqual({
      label: '已报名 · ¥80 保证金冻结中',
      action: 'registered',
      disabled: true,
    })
  })

  it('blocks an unregistered user after bidding starts', () => {
    expect(auctionAction({
      status: 2,
      registered: false,
      depositAmount: 80,
    })).toEqual({
      label: '未报名，无法出价',
      action: 'bid',
      disabled: true,
    })
  })

  it('does not let an older Redis event overwrite newer client state', () => {
    expect(shouldApplyRedisVersion(9, 8)).toBe(false)
    expect(shouldApplyRedisVersion(9, 9)).toBe(true)
    expect(shouldApplyRedisVersion(9, 10)).toBe(true)
  })

  it('merges personal detail without rolling back a newer live snapshot', () => {
    const current = auction()
    const staleDetail = auction({
      currentPrice: 860,
      currentBidderId: 9,
      currentBidderName: '旧竞买人',
      bidCount: 3,
      actualEndTime: '2026-07-28T12:08:00',
      status: 2,
      registered: true,
      registrationStatus: 1,
      registrationCount: 4,
      redisVersion: 8,
    })

    expect(mergePersonalAuctionDetail(current, staleDetail)).toMatchObject({
      currentPrice: 900,
      currentBidderId: 11,
      currentBidderName: '竞买人 #11',
      bidCount: 5,
      actualEndTime: '2026-07-28T12:10:00',
      redisVersion: 10,
      registered: true,
      registrationStatus: 1,
      registrationCount: 4,
    })
  })

  it('applies a detail snapshot when its Redis version is newer', () => {
    expect(mergePersonalAuctionDetail(auction(), auction({
      currentPrice: 940,
      bidCount: 7,
      redisVersion: 12,
    }))).toMatchObject({
      currentPrice: 940,
      bidCount: 7,
      redisVersion: 12,
    })
  })

  it('does not reuse a previous bidder name for another bidder', () => {
    expect(bidderDisplayName(11, '原竞买人', 12, null)).toBe('竞买人 #12')
    expect(bidderDisplayName(11, '原竞买人', 11, null)).toBe('原竞买人')
    expect(bidderDisplayName(11, '原竞买人', null, null)).toBe('')
  })

  it('keeps personal registration when a common snapshot reports its defaults', () => {
    const current = auction({ registered: true, registrationStatus: 1 })
    const common = auction({
      registered: false,
      registrationStatus: null,
      currentPrice: 920,
      redisVersion: 11,
    })

    expect(mergeCommonAuctionSnapshot(current, common)).toMatchObject({
      registered: true,
      registrationStatus: 1,
      currentPrice: 920,
      redisVersion: 11,
    })
  })

  it('keeps or derives bidder display names while applying a common snapshot', () => {
    expect(mergeCommonAuctionSnapshot(
      auction({ currentBidderId: 11, currentBidderName: '原竞买人' }),
      auction({ currentBidderId: 11, currentBidderName: '', redisVersion: 11 }),
    ).currentBidderName).toBe('原竞买人')

    expect(mergeCommonAuctionSnapshot(
      auction({ currentBidderId: 11, currentBidderName: '原竞买人' }),
      auction({ currentBidderId: 12, currentBidderName: '', redisVersion: 11 }),
    ).currentBidderName).toBe('竞买人 #12')
  })
})

describe('bid request identity', () => {
  it('reuses one request id until the click attempt settles', () => {
    const ids = ['request-1', 'request-2']
    const tracker = new BidRequestTracker(() => ids.shift()!)

    expect(tracker.current()).toBe('request-1')
    expect(tracker.current()).toBe('request-1')

    tracker.settle()

    expect(tracker.current()).toBe('request-2')
  })
})

describe('STOMP authentication headers', () => {
  it('sends a bearer token only in native CONNECT headers', () => {
    expect(stompConnectHeaders('signed-token')).toEqual({
      Authorization: 'Bearer signed-token',
    })
    expect(stompConnectHeaders(null)).toEqual({})
  })
})
