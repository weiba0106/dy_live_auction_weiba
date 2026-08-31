import { useCallback, useEffect, useState } from 'react'
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Flex,
  Row,
  Select,
  Skeleton,
  Statistic,
  Tag,
  Typography,
  message,
} from 'antd'
import {
  DollarOutlined,
  ReloadOutlined,
  SafetyCertificateOutlined,
} from '@ant-design/icons'
import { userApi } from '../../api/business'
import type {
  Order,
  PaymentResult,
  PaymentSimulationMode,
} from '../../types'
import {
  apiErrorCode,
  depositAmountLabel,
  orderAction,
  orderCountdown,
  paymentBreakdown,
  paymentStatusPresentation,
} from '../../features/order/model'

interface ApiResult<T> {
  data: T
}

type PayMode = PaymentSimulationMode | 'DEFAULT'

const money = (value: number) => `¥${Number(value || 0).toFixed(2)}`

function resultData<T>(response: unknown): T {
  return (response as ApiResult<T>).data
}

function errorText(error: unknown, fallback: string) {
  if (!error || typeof error !== 'object') return fallback
  const value = error as {
    message?: unknown
    response?: { data?: { message?: unknown } }
  }
  if (typeof value.response?.data?.message === 'string') return value.response.data.message
  return typeof value.message === 'string' ? value.message : fallback
}

export default function MyOrdersPage() {
  const [list, setList] = useState<Order[]>([])
  const [loading, setLoading] = useState(true)
  const [busyOrderId, setBusyOrderId] = useState<number | null>(null)
  const [payModes, setPayModes] = useState<Record<number, PayMode>>({})
  const [simulationResults, setSimulationResults] =
    useState<Record<number, PaymentSimulationMode>>({})
  const [now, setNow] = useState(() => new Date())

  const load = useCallback(async () => {
    setLoading(true)
    try {
      setList(resultData<Order[]>(await userApi.myOrders()) || [])
    } catch (error: unknown) {
      message.error(errorText(error, '订单加载失败'))
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    const loadTimer = window.setTimeout(load, 0)
    const clockTimer = window.setInterval(() => setNow(new Date()), 1000)
    return () => {
      window.clearTimeout(loadTimer)
      window.clearInterval(clockTimer)
    }
  }, [load])

  const updateFromPayment = useCallback((result: PaymentResult) => {
    setList((current) => current.map((order) => (
      order.id === result.orderId
        ? {
            ...order,
            status: result.orderStatus,
            payDeadline: result.payDeadline ?? order.payDeadline,
            protectUntil: result.protectUntil ?? order.protectUntil,
          }
        : order
    )))
  }, [])

  const runPaymentAction = async (
    orderId: number,
    action: () => Promise<unknown>,
    successText: string,
  ) => {
    setBusyOrderId(orderId)
    try {
      const result = resultData<PaymentResult>(await action())
      updateFromPayment(result)
      message.success(successText)
      await load()
    } catch (error: unknown) {
      if (apiErrorCode(error) === 403) {
        message.warning('当前环境已关闭支付模拟控制，请使用默认模拟支付或联系管理员。')
      } else {
        message.error(errorText(error, '支付操作失败，请稍后重试'))
      }
    } finally {
      setBusyOrderId(null)
    }
  }

  const handlePay = (orderId: number) => {
    const mode = payModes[orderId] ?? 'DEFAULT'
    return runPaymentAction(
      orderId,
      () => userApi.pay(orderId, mode === 'DEFAULT' ? undefined : mode),
      mode === 'PROCESSING' ? '模拟支付已提交，请等待确认' : '支付结果已更新',
    )
  }

  const handleRefresh = (orderId: number) => runPaymentAction(
    orderId,
    () => userApi.paymentStatus(orderId),
    '支付状态已刷新',
  )

  const handleSimulation = (orderId: number) => runPaymentAction(
    orderId,
    () => userApi.simulatePaymentResult(
      orderId,
      simulationResults[orderId] ?? 'SUCCESS',
    ),
    '模拟通道结果已更新',
  )

  const cards = list.map((order) => {
    const status = paymentStatusPresentation(order.status)
    const action = orderAction(order.status)
    const amounts = paymentBreakdown(order)
    const countdown = orderCountdown(
      order.status,
      order.payDeadline,
      order.protectUntil,
      now,
    )
    const canControlSimulation = [3, 4, 5].includes(order.status)

    return (
      <Card
        key={order.id}
        style={{
          borderRadius: 18,
          border: '1px solid #e2dbcf',
          background: 'linear-gradient(145deg, #fffefa 0%, #fbf7ef 100%)',
          boxShadow: '0 14px 38px rgba(27,48,62,0.07)',
          overflow: 'hidden',
        }}
        styles={{ body: { padding: 20 } }}
      >
        <Flex justify="space-between" align="flex-start" gap={12} wrap>
          <div>
            <Typography.Text style={{ color: '#7a858d', fontSize: 12 }}>
              订单 #{order.id} · 拍品 #{order.itemId}
            </Typography.Text>
            <Flex gap={8} align="center" style={{ marginTop: 7 }}>
              <Typography.Title level={4} style={{ color: '#173247', margin: 0 }}>
                {status.title}
              </Typography.Title>
              <Tag color={status.color}>{action.label}</Tag>
            </Flex>
          </div>
          {[1, 4, 5].includes(order.status) && (
            <div style={{ textAlign: 'right' }}>
              <Typography.Text style={{ color: '#7a858d', fontSize: 12 }}>
                {order.status === 5 ? '保护期确认' : '支付截止倒计时'}
              </Typography.Text>
              <div style={{
                color: countdown.expired ? '#b84c48' : '#173247',
                fontSize: 24,
                fontWeight: 800,
                fontVariantNumeric: 'tabular-nums',
              }}>
                {countdown.text}
              </div>
            </div>
          )}
        </Flex>

        <Alert
          type={order.status === 3 ? 'warning' : order.status === 2 ? 'success' : 'info'}
          showIcon
          message={status.description}
          style={{ margin: '16px 0', borderRadius: 12 }}
        />

        <Row gutter={[12, 12]}>
          <Col xs={24} sm={8}>
            <Statistic
              title={<span style={{ color: '#7a858d' }}>成交价</span>}
              value={amounts.finalPrice}
              precision={2}
              prefix="¥"
              valueStyle={{ color: '#173247', fontSize: 21 }}
            />
          </Col>
          <Col xs={12} sm={8}>
            <Statistic
              title={<span style={{ color: '#7a858d' }}>{depositAmountLabel(order.status)}</span>}
              value={amounts.depositOffset}
              precision={2}
              prefix="− ¥"
              valueStyle={{ color: '#4b876d', fontSize: 21 }}
            />
          </Col>
          <Col xs={12} sm={8}>
            <Statistic
              title={<span style={{ color: '#7a858d' }}>应付尾款</span>}
              value={amounts.payable}
              precision={2}
              prefix="¥"
              valueStyle={{ color: '#28745a', fontSize: 21, fontWeight: 800 }}
            />
          </Col>
        </Row>

        <Flex gap={10} wrap align="center" style={{ marginTop: 18 }}>
          {order.status === 1 && (
            <Select<PayMode>
              value={payModes[order.id] ?? 'DEFAULT'}
              onChange={(value) => setPayModes((current) => ({
                ...current,
                [order.id]: value,
              }))}
              options={[
                { value: 'DEFAULT', label: '默认模拟成功' },
                { value: 'PROCESSING', label: '开发模拟：处理中' },
                { value: 'FAILED', label: '开发模拟：失败' },
              ]}
              style={{ minWidth: 180 }}
            />
          )}
          {!action.disabled && (
            <Button
              type="primary"
              icon={<DollarOutlined />}
              loading={busyOrderId === order.id}
              onClick={() => handlePay(order.id)}
              style={{ borderRadius: 18, background: '#28745a' }}
            >
              模拟支付 {money(order.payableAmount)}
            </Button>
          )}
          {action.canRefresh && (
            <Button
              icon={<ReloadOutlined />}
              loading={busyOrderId === order.id}
              onClick={() => handleRefresh(order.id)}
              style={{ borderRadius: 18 }}
            >
              刷新支付状态
            </Button>
          )}
          {canControlSimulation && (
            <>
              <Select<PaymentSimulationMode>
                value={simulationResults[order.id] ?? 'SUCCESS'}
                onChange={(value) => setSimulationResults((current) => ({
                  ...current,
                  [order.id]: value,
                }))}
                options={[
                  { value: 'SUCCESS', label: '模拟通道成功' },
                  { value: 'PROCESSING', label: '模拟通道处理中' },
                  { value: 'FAILED', label: '模拟通道失败' },
                ]}
                style={{ minWidth: 170 }}
              />
              <Button
                loading={busyOrderId === order.id}
                onClick={() => handleSimulation(order.id)}
              >
                设置开发结果
              </Button>
            </>
          )}
        </Flex>

        <Flex gap={6} align="center" style={{ marginTop: 15, color: '#7d888f' }}>
          <SafetyCertificateOutlined />
          <Typography.Text style={{ color: 'inherit', fontSize: 12 }}>
            未中标保证金退回；中标后抵扣成交款；支付超时按规则罚没
          </Typography.Text>
        </Flex>
      </Card>
    )
  })

  return (
    <div style={{ maxWidth: 920, margin: '0 auto', padding: '24px 16px 48px', textAlign: 'left' }}>
      <Typography.Text style={{ color: '#a67d3f', fontSize: 10, fontWeight: 700, letterSpacing: '0.16em' }}>
        MY PURCHASES
      </Typography.Text>
      <Typography.Title level={3} style={{ color: '#153046', margin: '6px 0 4px', fontFamily: 'Georgia, "Songti SC", serif' }}>
        我的成交订单
      </Typography.Title>
      <Typography.Paragraph style={{ color: '#7b868e', marginBottom: 20 }}>
        支付成功与超时关闭由订单版本竞争裁决，页面状态可随时刷新。
      </Typography.Paragraph>
      {loading && list.length === 0 ? (
        <Card style={{ borderRadius: 18 }}><Skeleton active /></Card>
      ) : list.length === 0 ? (
        <Empty
          description={<span style={{ color: '#889198' }}>暂无成交订单</span>}
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          style={{ padding: 64 }}
        />
      ) : (
        <Flex vertical gap={16}>{cards}</Flex>
      )}
    </div>
  )
}
