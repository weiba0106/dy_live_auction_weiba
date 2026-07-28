export interface AuctionRuleState {
  registrationCount: number
  status: number
}

export interface StartConfirmation {
  title: string
  content: string
  warning: boolean
}

export function canEditRules(item: AuctionRuleState) {
  return item.status === 1 && item.registrationCount === 0
}

export function calculateDeposit(startPrice: number) {
  return Math.round((startPrice * 0.1 + Number.EPSILON) * 100) / 100
}

export function estimatedFrozenDepositTotal(
  registrationCount: number,
  depositAmount: number,
) {
  return Math.round((registrationCount * depositAmount + Number.EPSILON) * 100) / 100
}

export function startWarning(registrationCount: number): StartConfirmation {
  if (registrationCount === 0) {
    return {
      title: '暂无用户报名，仍要开始吗？',
      content: '开始后报名立即关闭，并重建 Redis 实时状态。当前没有用户报名，竞拍仍可开始。',
      warning: true,
    }
  }
  return {
    title: '确认开始竞拍？',
    content: `已有 ${registrationCount} 人报名。开始后报名立即关闭，并重建 Redis 实时状态。`,
    warning: false,
  }
}
