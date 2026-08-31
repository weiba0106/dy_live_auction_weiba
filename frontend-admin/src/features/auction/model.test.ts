import { describe, expect, it } from 'vitest'
import {
  calculateDeposit,
  canEditRules,
  estimatedFrozenDepositTotal,
  startWarning,
} from './model'

describe('admin auction rules', () => {
  it('locks bidding rules after the first registration', () => {
    expect(canEditRules({ registrationCount: 1, status: 1 })).toBe(false)
  })

  it('allows rule editing before the first registration', () => {
    expect(canEditRules({ registrationCount: 0, status: 1 })).toBe(true)
  })

  it('keeps non-pending auction rules locked', () => {
    expect(canEditRules({ registrationCount: 0, status: 2 })).toBe(false)
  })

  it('requires confirmation but allows zero-registration start', () => {
    expect(startWarning(0)).toEqual({
      title: '暂无用户报名，仍要开始吗？',
      content: '开始后报名立即关闭，并重建 Redis 实时状态。当前没有用户报名，竞拍仍可开始。',
      warning: true,
    })
  })

  it('uses the regular confirmation after users register', () => {
    expect(startWarning(3).warning).toBe(false)
    expect(startWarning(3).title).toBe('确认开始竞拍？')
  })

  it('previews the fixed ten-percent deposit at currency precision', () => {
    expect(calculateDeposit(800)).toBe(80)
    expect(calculateDeposit(10.05)).toBe(1.01)
  })

  it('derives the pending frozen total from registration count and deposit', () => {
    expect(estimatedFrozenDepositTotal(3, 80)).toBe(240)
  })
})
