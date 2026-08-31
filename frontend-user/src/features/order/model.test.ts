import { describe, expect, it } from 'vitest'
import {
  apiErrorCode,
  depositAmountLabel,
  formatPaymentCountdown,
  orderCountdown,
  orderAction,
  paymentBreakdown,
  paymentStatusPresentation,
} from './model'

describe('order view model', () => {
  it('shows the deposit offset and remaining tail', () => {
    expect(paymentBreakdown({
      finalPrice: 1260,
      depositAmount: 80,
      payableAmount: 1180,
    })).toEqual({
      finalPrice: 1260,
      depositOffset: 80,
      payable: 1180,
    })
  })

  it.each([
    [1, { label: '模拟支付', disabled: false, canRefresh: false }],
    [4, { label: '支付处理中', disabled: true, canRefresh: true }],
    [5, { label: '支付确认中', disabled: true, canRefresh: true }],
    [2, { label: '支付成功', disabled: true, canRefresh: false }],
    [3, { label: '订单已关闭', disabled: true, canRefresh: true }],
    [7, { label: '迟到支付退款中', disabled: true, canRefresh: true }],
    [8, { label: '退款已完成', disabled: true, canRefresh: false }],
  ])('maps order status %i to the correct actions', (status, expected) => {
    expect(orderAction(status)).toEqual(expected)
  })

  it('never presents payment processing as a failure', () => {
    expect(paymentStatusPresentation(4).description).toContain('处理中')
    expect(paymentStatusPresentation(5).description).toContain('确认')
    expect(paymentStatusPresentation(4).description).not.toContain('失败')
    expect(paymentStatusPresentation(5).description).not.toContain('失败')
  })

  it('explains deposit forfeiture after timeout close', () => {
    expect(paymentStatusPresentation(3).description).toContain('保证金已按规则罚没')
  })

  it('formats a payment deadline countdown and clamps it at zero', () => {
    const now = new Date('2026-07-28T10:00:00Z')
    expect(formatPaymentCountdown('2026-07-28T10:02:05Z', now))
      .toEqual({ expired: false, text: '02:05' })
    expect(formatPaymentCountdown('2026-07-28T09:59:59Z', now))
      .toEqual({ expired: true, text: '00:00' })
  })

  it('recognizes disabled simulation from HTTP and business error codes', () => {
    expect(apiErrorCode({ response: { status: 403 } })).toBe(403)
    expect(apiErrorCode({ code: 403, message: 'forbidden' })).toBe(403)
    expect(apiErrorCode({
      response: { status: 400, data: { code: 403 } },
    })).toBe(403)
  })

  it('presents closed and refunded deposits as forfeited rather than offset', () => {
    expect(depositAmountLabel(2)).toBe('保证金抵扣')
    expect(depositAmountLabel(3)).toBe('保证金罚没')
    expect(depositAmountLabel(7)).toBe('保证金罚没')
    expect(depositAmountLabel(8)).toBe('保证金罚没')
  })

  it('uses the protection deadline while payment is confirming', () => {
    const now = new Date('2026-07-28T10:16:00Z')
    expect(orderCountdown(
      5,
      '2026-07-28T10:15:00Z',
      '2026-07-28T10:18:00Z',
      now,
    )).toEqual({ expired: false, text: '02:00' })
  })
})
