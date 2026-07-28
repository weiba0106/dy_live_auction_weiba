import { useEffect, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import {
  Button,
  Card,
  Col,
  Descriptions,
  Row,
  Statistic,
  Tag,
  Tooltip,
} from 'antd'
import { auctionApi } from '../../api/business'
import { estimatedFrozenDepositTotal } from '../../features/auction/model'
import { AuctionStatusMap } from '../../types'
import type { AuctionItem } from '../../types'

interface ApiResult<T> {
  data: T
}

export default function AuctionDetailPage() {
  const { id } = useParams()
  const navigate = useNavigate()
  const [item, setItem] = useState<AuctionItem | null>(null)

  useEffect(() => {
    if (!id) return
    let active = true
    auctionApi.detail(Number(id)).then((response: unknown) => {
      if (active) setItem((response as ApiResult<AuctionItem>).data)
    })
    return () => { active = false }
  }, [id])

  if (!item) return null
  const status = AuctionStatusMap[item.status]
  const estimatedFrozen = estimatedFrozenDepositTotal(
    item.registrationCount || 0,
    item.depositAmount || 0,
  )

  return (
    <Card title={`${item.name} · 竞拍详情`}>
      <Row gutter={[16, 16]} style={{ marginBottom: 20 }}>
        <Col xs={24} sm={8}>
          <Card size="small"><Statistic title="报名人数" value={item.registrationCount || 0} suffix="人" /></Card>
        </Col>
        <Col xs={24} sm={8}>
          <Card size="small"><Statistic title="单人保证金" value={item.depositAmount || 0} precision={2} prefix="¥" /></Card>
        </Col>
        <Col xs={24} sm={8}>
          <Tooltip title="报名/竞拍阶段按报名人数 × 单人保证金估算，实际持久化冻结汇总待后端接口补充">
            <Card size="small">
              <Statistic title="估算冻结保证金" value={estimatedFrozen} precision={2} prefix="¥" />
            </Card>
          </Tooltip>
        </Col>
      </Row>
      <Descriptions bordered column={{ xs: 1, sm: 2 }}>
        <Descriptions.Item label="状态"><Tag color={status?.color}>{status?.text}</Tag></Descriptions.Item>
        <Descriptions.Item label="商品名称">{item.name}</Descriptions.Item>
        <Descriptions.Item label="描述">{item.description || '无'}</Descriptions.Item>
        <Descriptions.Item label="图片">{item.images || '无'}</Descriptions.Item>
        <Descriptions.Item label="起拍价">¥{Number(item.startPrice).toFixed(2)}</Descriptions.Item>
        <Descriptions.Item label="保证金比例">{Number(item.depositRate || 0.1) * 100}%</Descriptions.Item>
        <Descriptions.Item label="加价幅度">¥{Number(item.incrementAmount).toFixed(2)}</Descriptions.Item>
        <Descriptions.Item label="封顶价">{item.maxPrice ? `¥${Number(item.maxPrice).toFixed(2)}` : '无上限'}</Descriptions.Item>
        <Descriptions.Item label="时长">{item.durationMinutes} 分钟</Descriptions.Item>
        <Descriptions.Item label="延时规则">结束前出价延时 {item.delaySeconds} 秒</Descriptions.Item>
        <Descriptions.Item label="当前最高价">¥{Number(item.currentPrice).toFixed(2)}</Descriptions.Item>
        <Descriptions.Item label="最高出价者">{item.currentBidderName || '暂无'}</Descriptions.Item>
        <Descriptions.Item label="出价次数">{item.bidCount || 0}</Descriptions.Item>
        <Descriptions.Item label="Redis 版本">{item.redisVersion ?? '-'}</Descriptions.Item>
        <Descriptions.Item label="开始时间">{item.startTime || '-'}</Descriptions.Item>
        <Descriptions.Item label="计划结束时间">{item.plannedEndTime || '-'}</Descriptions.Item>
        <Descriptions.Item label="实际结束时间">{item.actualEndTime || '-'}</Descriptions.Item>
      </Descriptions>
      <div style={{ marginTop: 16 }}>
        <Button onClick={() => navigate('/admin/auctions')}>返回列表</Button>
      </div>
    </Card>
  )
}
