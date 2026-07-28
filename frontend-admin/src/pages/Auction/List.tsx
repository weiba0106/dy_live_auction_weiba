import { useCallback, useEffect, useState } from 'react'
import {
  Button,
  Input,
  Modal,
  Space,
  Table,
  Tag,
  Tooltip,
  Typography,
  message,
} from 'antd'
import { ExclamationCircleFilled, PlusOutlined } from '@ant-design/icons'
import { useNavigate } from 'react-router-dom'
import { auctionApi } from '../../api/business'
import {
  estimatedFrozenDepositTotal,
  startWarning,
} from '../../features/auction/model'
import { AuctionStatusMap } from '../../types'
import type { AuctionItem } from '../../types'

interface PageResult<T> {
  records: T[]
  total: number
}

interface ApiResult<T> {
  data: T
}

export default function AuctionListPage() {
  const [list, setList] = useState<AuctionItem[]>([])
  const [total, setTotal] = useState(0)
  const [page, setPage] = useState(1)
  const [loading, setLoading] = useState(false)
  const navigate = useNavigate()

  const load = useCallback(async (currentPage: number) => {
    setLoading(true)
    try {
      const response = await auctionApi.myList(currentPage, 10)
      const data = (response as unknown as ApiResult<PageResult<AuctionItem>>).data
      setList(data?.records || [])
      setTotal(data?.total || 0)
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    const timer = window.setTimeout(() => load(page), 0)
    return () => window.clearTimeout(timer)
  }, [load, page])

  const handleStart = (item: AuctionItem) => {
    const confirmation = startWarning(item.registrationCount)
    Modal.confirm({
      icon: confirmation.warning ? <ExclamationCircleFilled style={{ color: '#faad14' }} /> : undefined,
      title: confirmation.title,
      content: confirmation.content,
      okText: '确认开始',
      cancelText: '暂不开始',
      okButtonProps: confirmation.warning ? { danger: true } : undefined,
      onOk: async () => {
        await auctionApi.start(item.id)
        message.success('竞拍已开始，报名已关闭')
        await load(page)
      },
    })
  }

  const handleCancel = (id: number) => {
    let reason = ''
    Modal.confirm({
      title: '取消竞拍',
      content: (
        <Input
          placeholder="请输入取消原因"
          onChange={(event) => { reason = event.target.value }}
        />
      ),
      okText: '确认取消',
      okButtonProps: { danger: true },
      onOk: async () => {
        await auctionApi.cancel(id, reason.trim() || '主播取消')
        message.success('竞拍已取消，相关保证金将按规则释放')
        await load(page)
      },
    })
  }

  const columns = [
    { title: 'ID', dataIndex: 'id', width: 60 },
    {
      title: '商品',
      dataIndex: 'name',
      render: (name: string, item: AuctionItem) => (
        <Space direction="vertical" size={0}>
          <Typography.Text strong>{name}</Typography.Text>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            起拍 ¥{Number(item.startPrice).toFixed(2)} · 保证金 ¥{Number(item.depositAmount).toFixed(2)}
          </Typography.Text>
        </Space>
      ),
    },
    {
      title: '报名与保证金',
      key: 'registrations',
      render: (_: unknown, item: AuctionItem) => (
        <Space direction="vertical" size={0}>
          <Typography.Text>{item.registrationCount || 0} 人报名</Typography.Text>
          <Tooltip title="后端未返回冻结汇总；报名/竞拍阶段按报名人数 × 单人保证金估算">
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              估算冻结 ¥{estimatedFrozenDepositTotal(
                item.registrationCount || 0,
                item.depositAmount || 0,
              ).toFixed(2)}
            </Typography.Text>
          </Tooltip>
        </Space>
      ),
    },
    {
      title: '当前价 / 出价',
      key: 'bid',
      render: (_: unknown, item: AuctionItem) => (
        <span>¥{Number(item.currentPrice).toFixed(2)} / {item.bidCount || 0} 次</span>
      ),
    },
    {
      title: '状态',
      dataIndex: 'status',
      render: (value: number) => {
        const status = AuctionStatusMap[value]
        return <Tag color={status?.color}>{status?.text || '未知'}</Tag>
      },
    },
    {
      title: '操作',
      key: 'actions',
      render: (_: unknown, item: AuctionItem) => (
        <Space wrap>
          {item.status === 1 && (
            <>
              <Button type="primary" size="small" onClick={() => handleStart(item)}>
                开始
              </Button>
              <Button size="small" onClick={() => navigate(`/admin/auctions/${item.id}/edit`)}>
                修改
              </Button>
            </>
          )}
          {item.status === 2 && (
            <Button size="small" danger onClick={() => handleCancel(item.id)}>取消</Button>
          )}
          <Button type="link" size="small" onClick={() => navigate(`/admin/auctions/${item.id}`)}>
            详情
          </Button>
        </Space>
      ),
    },
  ]

  return (
    <div>
      <div style={{ marginBottom: 16, display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
        <div>
          <h3 style={{ marginBottom: 2 }}>竞拍管理</h3>
          <Typography.Text type="secondary">管理报名、保证金规则与 Redis 实时竞拍状态</Typography.Text>
        </div>
        <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate('/admin/auctions/create')}>
          发布竞拍
        </Button>
      </div>
      <Table
        dataSource={list}
        columns={columns}
        rowKey="id"
        loading={loading}
        scroll={{ x: 920 }}
        pagination={{ current: page, total, onChange: setPage }}
      />
    </div>
  )
}
