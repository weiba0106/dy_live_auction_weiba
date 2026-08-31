export interface PaymentAmounts {
  finalPrice: number
  depositAmount: number
  payableAmount: number
}

export interface PaymentBreakdown {
  finalPrice: number
  depositOffset: number
  payable: number
}

export interface OrderAction {
  label: string
  disabled: boolean
  canRefresh: boolean
}

export interface PaymentStatusPresentation {
  title: string
  description: string
  color: string
}

const actions: Record<number, OrderAction> = {
  1: { label: '模拟支付', disabled: false, canRefresh: false },
  2: { label: '支付成功', disabled: true, canRefresh: false },
  3: { label: '订单已关闭', disabled: true, canRefresh: true },
  4: { label: '支付处理中', disabled: true, canRefresh: true },
  5: { label: '支付确认中', disabled: true, canRefresh: true },
  6: { label: '订单关闭处理中', disabled: true, canRefresh: true },
  7: { label: '迟到支付退款中', disabled: true, canRefresh: true },
  8: { label: '退款已完成', disabled: true, canRefresh: false },
}

const presentations: Record<number, PaymentStatusPresentation> = {
  1: {
    title: '等待支付',
    description: '请在倒计时结束前支付应付尾款。',
    color: 'orange',
  },
  2: {
    title: '支付成功',
    description: '尾款支付成功，保证金已抵扣成交款。',
    color: 'success',
  },
  3: {
    title: '订单已关闭',
    description: '订单已超时关闭，保证金已按规则罚没。',
    color: 'default',
  },
  4: {
    title: '支付处理中',
    description: '支付结果处理中，请勿重复支付，可稍后刷新。',
    color: 'processing',
  },
  5: {
    title: '支付确认中',
    description: '正在确认最后一笔支付结果，预计 1–3 分钟，请勿重复支付。',
    color: 'processing',
  },
  6: {
    title: '订单关闭处理中',
    description: '正在核对支付结果并关闭订单，请稍后刷新。',
    color: 'warning',
  },
  7: {
    title: '迟到支付退款中',
    description: '支付结果在订单关闭后到达，尾款正在原路退款。',
    color: 'warning',
  },
  8: {
    title: '退款已完成',
    description: '迟到支付的尾款已退款；超时罚没的保证金不退回。',
    color: 'cyan',
  },
}

export function paymentBreakdown(amounts: PaymentAmounts): PaymentBreakdown {
  return {
    finalPrice: amounts.finalPrice,
    depositOffset: amounts.depositAmount,
    payable: amounts.payableAmount,
  }
}

export function orderAction(status: number): OrderAction {
  return actions[status] ?? {
    label: '状态待确认',
    disabled: true,
    canRefresh: true,
  }
}

export function paymentStatusPresentation(status: number): PaymentStatusPresentation {
  return presentations[status] ?? {
    title: '状态待确认',
    description: '订单状态暂未识别，请刷新后重试。',
    color: 'default',
  }
}

export function apiErrorCode(error: unknown) {
  if (!error || typeof error !== 'object') return undefined
  const value = error as {
    code?: unknown
    response?: {
      status?: unknown
      data?: { code?: unknown }
    }
  }
  if (typeof value.response?.data?.code === 'number') return value.response.data.code
  if (typeof value.code === 'number') return value.code
  if (typeof value.response?.status === 'number') return value.response.status
  return undefined
}

export function depositAmountLabel(status: number) {
  if ([3, 7, 8].includes(status)) return '保证金罚没'
  if (status === 6) return '保证金处理中'
  return '保证金抵扣'
}

export function formatPaymentCountdown(
  deadline: string | null,
  now = new Date(),
): { expired: boolean; text: string } {
  if (!deadline) return { expired: false, text: '--:--' }
  const remainingMs = new Date(deadline).getTime() - now.getTime()
  if (!Number.isFinite(remainingMs) || remainingMs <= 0) {
    return { expired: true, text: '00:00' }
  }
  const totalSeconds = Math.ceil(remainingMs / 1000)
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  return {
    expired: false,
    text: `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`,
  }
}

export function orderCountdown(
  status: number,
  payDeadline: string | null,
  protectUntil: string | null,
  now = new Date(),
) {
  return formatPaymentCountdown(
    status === 5 && protectUntil ? protectUntil : payDeadline,
    now,
  )
}
