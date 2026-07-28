import { useCallback, useEffect, useState } from 'react'
import { Table, Button, Tag, message, Empty } from 'antd'
import { DollarOutlined } from '@ant-design/icons'
import { userApi } from '../../api/business'

const OrderStatusMap: Record<number, { text: string; color: string }> = {
  1: { text: '待付款', color: 'orange' },
  2: { text: '已付款', color: 'green' },
  3: { text: '已取消', color: 'default' },
}

interface OrderRecord {
  id: number
  itemId: number
  finalPrice: number
  status: number
  createdAt: string
  paidAt: string | null
}

interface ApiResult<T> {
  data: T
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
  const [list, setList] = useState<OrderRecord[]>([])
  const [loading, setLoading] = useState(true)
  const load = useCallback(() => {
    setLoading(true)
    userApi.myOrders()
      .then((response) => setList((response as unknown as ApiResult<OrderRecord[]>).data || []))
      .finally(() => setLoading(false))
  }, [])
  useEffect(() => {
    const timer = window.setTimeout(load, 0)
    return () => window.clearTimeout(timer)
  }, [load])

  const handlePay = async (orderId: number) => {
    try { await userApi.pay(orderId); message.success('🎉 支付成功！'); load() }
    catch (error: unknown) { message.error(errorText(error, '支付失败')) }
  }

  const columns = [
    { title: '订单', dataIndex: 'id', width: 70, render: (v: number) => <span style={{ color: 'rgba(255,255,255,0.3)', fontSize: 12 }}>#{v}</span> },
    { title: '拍品ID', dataIndex: 'itemId', width: 70 },
    { title: '成交价', dataIndex: 'finalPrice', render: (v: number) => <b style={{ color: '#fe2c55', fontSize: 15 }}>¥{v}</b> },
    { title: '状态', dataIndex: 'status', render: (v: number) => <Tag color={OrderStatusMap[v]?.color}>{OrderStatusMap[v]?.text}</Tag> },
    { title: '成交时间', dataIndex: 'createdAt' },
    { title: '付款时间', dataIndex: 'paidAt', render: (v: string | null) => v || '-' },
    {
      title: '', key: 'actions', width: 80,
      render: (_: unknown, r: OrderRecord) =>
        r.status === 1 ? <Button type="primary" size="small" ghost icon={<DollarOutlined />} style={{ borderRadius: 16, borderColor: '#fe2c55', color: '#fe2c55' }} onClick={() => handlePay(r.id)}>付款</Button> : null,
    },
  ]

  return (
    <div style={{ maxWidth: 800, margin: '0 auto', padding: '20px 16px' }}>
      <h3 style={{ color: '#fff', fontWeight: 700, fontSize: 18, marginBottom: 16 }}>我的订单</h3>
      {list.length === 0 ? <Empty description={<span style={{ color: 'rgba(255,255,255,0.3)' }}>暂无订单</span>} image={Empty.PRESENTED_IMAGE_SIMPLE} style={{ padding: 60 }} /> :
        <Table dataSource={list} columns={columns} rowKey="id" loading={loading} size="small"
          style={{ background: 'transparent' }}
          pagination={false} />}
    </div>
  )
}
