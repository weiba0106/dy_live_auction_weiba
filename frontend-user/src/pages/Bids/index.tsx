import { useEffect, useState } from 'react'
import { Card, Table, Tag, Typography } from 'antd'
import { userApi } from '../../api/business'

interface BidRecord {
  id: number
  itemId: number
  bidAmount: number
  bidTime: string
  isValid: number
}

interface ApiResult<T> {
  data: T
}

export default function MyBidsPage() {
  const [list, setList] = useState<BidRecord[]>([])
  const [loading, setLoading] = useState(true)

  useEffect(() => {
    userApi.myBids()
      .then((response) => setList((response as unknown as ApiResult<BidRecord[]>).data || []))
      .finally(() => setLoading(false))
  }, [])

  const columns = [
    { title: '拍品ID', dataIndex: 'itemId', width: 80 },
    { title: '出价金额', dataIndex: 'bidAmount', render: (v: number) => <b style={{ color: '#28745a' }}>¥{v}</b> },
    { title: '出价时间', dataIndex: 'bidTime' },
    {
      title: '状态', dataIndex: 'isValid',
      render: (v: number) => <Tag color={v ? 'green' : 'default'}>{v ? '领先' : '被超越'}</Tag>,
    },
  ]

  return (
    <div style={{ maxWidth: 880, margin: '0 auto', padding: '38px 16px 56px', textAlign: 'left' }}>
      <Typography.Text style={{ color: '#a67d3f', fontSize: 10, fontWeight: 700, letterSpacing: '0.16em' }}>
        MY BIDDING HISTORY
      </Typography.Text>
      <Typography.Title level={3} style={{ color: '#153046', margin: '6px 0 4px', fontFamily: 'Georgia, "Songti SC", serif' }}>
        我的出价记录
      </Typography.Title>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 20 }}>
        查看每一次有效竞价，以及当前是否仍处于领先位置。
      </Typography.Paragraph>
      <Card bordered={false} style={{ border: '1px solid #e2dbcf', borderRadius: 16, boxShadow: '0 12px 34px rgba(27,48,62,.06)' }}>
        <Table
          dataSource={list}
          columns={columns}
          rowKey="id"
          loading={loading}
          size="middle"
          pagination={false}
          locale={{ emptyText: '暂无出价记录' }}
        />
      </Card>
    </div>
  )
}
