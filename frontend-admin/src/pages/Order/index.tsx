import { useEffect, useState } from 'react'
import { Space, Table, Tag, Typography } from 'antd'
import { orderApi } from '../../api/business'
import type { Order } from '../../types'

interface ApiResult<T> {
  data: T
}

const OrderStatusMap: Record<number, { text: string; color: string }> = {
  1: { text: '待付款', color: 'orange' },
  2: { text: '已付款', color: 'green' },
  3: { text: '已关闭', color: 'default' },
  4: { text: '支付中', color: 'processing' },
  5: { text: '支付确认中', color: 'processing' },
  6: { text: '关闭处理中', color: 'warning' },
  7: { text: '迟到支付退款中', color: 'warning' },
  8: { text: '已退款', color: 'cyan' },
}

function settlementText(order: Order) {
  switch (order.status) {
    case 2:
      return '保证金已抵扣，尾款支付成功'
    case 3:
      return '保证金超时罚没，订单已关闭'
    case 5:
      return '保护期内确认最后一笔支付'
    case 7:
      return '迟到支付退款中，超时保证金不退'
    case 8:
      return '迟到尾款已退款，超时保证金不退'
    default:
      return '-'
  }
}

export default function OrderListPage() {
  const [list, setList] = useState<Order[]>([])
  const [loading, setLoading] = useState(true)

  useEffect(() => {
    let active = true
    orderApi.myOrders()
      .then((response: unknown) => {
        if (active) setList((response as ApiResult<Order[]>).data || [])
      })
      .finally(() => {
        if (active) setLoading(false)
      })
    return () => { active = false }
  }, [])

  const columns = [
    { title: '订单 ID', dataIndex: 'id', width: 88, fixed: 'left' as const },
    { title: '拍品 ID', dataIndex: 'itemId', width: 88 },
    { title: '买家 ID', dataIndex: 'buyerId', width: 88 },
    {
      title: '金额拆分',
      key: 'amounts',
      width: 180,
      render: (_: unknown, order: Order) => (
        <Space direction="vertical" size={0}>
          <Typography.Text>成交 ¥{Number(order.finalPrice).toFixed(2)}</Typography.Text>
          <Typography.Text type="secondary">保证金金额 ¥{Number(order.depositAmount).toFixed(2)}</Typography.Text>
          <Typography.Text strong>应付尾款 ¥{Number(order.payableAmount).toFixed(2)}</Typography.Text>
        </Space>
      ),
    },
    {
      title: '支付状态',
      dataIndex: 'status',
      width: 140,
      render: (value: number) => {
        const status = OrderStatusMap[value]
        return <Tag color={status?.color}>{status?.text || '未知'}</Tag>
      },
    },
    { title: '支付截止', dataIndex: 'payDeadline', width: 175, render: (value: string | null) => value || '-' },
    { title: '保护期截止', dataIndex: 'protectUntil', width: 175, render: (value: string | null) => value || '-' },
    {
      title: '关闭 / 退款结果',
      key: 'result',
      width: 220,
      render: (_: unknown, order: Order) => settlementText(order),
    },
    { title: '付款时间', dataIndex: 'paidAt', width: 175, render: (value: string | null) => value || '-' },
    { title: '关闭时间', dataIndex: 'closedAt', width: 175, render: (value: string | null) => value || '-' },
  ]

  return (
    <div>
      <h3 style={{ marginBottom: 2 }}>订单与支付</h3>
      <Typography.Paragraph type="secondary">
        查看支付截止、保护期、保证金抵扣或罚没，以及迟到支付退款结果。
      </Typography.Paragraph>
      <Table
        dataSource={list}
        columns={columns}
        rowKey="id"
        loading={loading}
        scroll={{ x: 1450 }}
      />
    </div>
  )
}
