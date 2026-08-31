import { useEffect, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import {
  Alert,
  Avatar,
  Button,
  Card,
  Col,
  Descriptions,
  Result,
  Row,
  Skeleton,
  Space,
  Statistic,
  Tag,
  Timeline,
  Tooltip,
  Typography,
} from 'antd'
import {
  ArrowLeftOutlined,
  CalendarOutlined,
  CheckCircleFilled,
  ClockCircleOutlined,
  CopyOutlined,
  DollarOutlined,
  FieldTimeOutlined,
  ShopOutlined,
  TeamOutlined,
  TrophyFilled,
  UserOutlined,
} from '@ant-design/icons'
import { auctionApi } from '../../api/business'
import { estimatedFrozenDepositTotal } from '../../features/auction/model'
import { AuctionStatusMap } from '../../types'
import type { AuctionItem } from '../../types'
import './Detail.css'

interface ApiResult<T> {
  data: T
}

function money(value: number | null | undefined) {
  return `¥${Number(value || 0).toFixed(2)}`
}

function dateTime(value: string | null | undefined) {
  return value ? value.replace('T', ' ') : '-'
}

function bidderName(name: string | null | undefined, id: number | null | undefined) {
  return name || (id ? `用户 #${id}` : '暂无')
}

function firstImage(images: string | null | undefined) {
  if (!images) return ''
  try {
    const parsed = JSON.parse(images) as unknown
    return Array.isArray(parsed) && typeof parsed[0] === 'string' ? parsed[0] : images
  } catch {
    return images
  }
}

export default function AuctionDetailPage() {
  const { id } = useParams()
  const navigate = useNavigate()
  const [item, setItem] = useState<AuctionItem | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState(false)

  useEffect(() => {
    if (!id) return

    let active = true
    auctionApi.detail(Number(id))
      .then((response: unknown) => {
        if (active) setItem((response as ApiResult<AuctionItem>).data)
      })
      .catch(() => {
        if (active) setError(true)
      })
      .finally(() => {
        if (active) setLoading(false)
      })

    return () => { active = false }
  }, [id])

  if (!id) {
    return (
      <div className="auction-detail-page">
        <Result
          status="warning"
          title="缺少拍品 ID"
          extra={<Button type="primary" onClick={() => navigate('/admin/auctions')}>返回竞拍管理</Button>}
        />
      </div>
    )
  }

  if (loading) {
    return (
      <div className="auction-detail-page">
        <Card className="auction-section loading-card">
          <Skeleton active paragraph={{ rows: 8 }} />
        </Card>
      </div>
    )
  }

  if (error || !item) {
    return (
      <div className="auction-detail-page">
        <Result
          status="warning"
          title="暂时无法加载拍品详情"
          subTitle="请确认拍品仍然存在，或稍后重试。"
          extra={<Button type="primary" onClick={() => navigate('/admin/auctions')}>返回竞拍管理</Button>}
        />
      </div>
    )
  }

  const status = AuctionStatusMap[item.status] || { text: '未知状态', color: 'default' }
  const estimatedFrozen = estimatedFrozenDepositTotal(
    item.registrationCount || 0,
    item.depositAmount || 0,
  )
  const winnerId = item.winnerId ?? (item.status === 4 ? item.currentBidderId : null)
  const winnerName = bidderName(
    item.winnerName || (winnerId === item.currentBidderId ? item.currentBidderName : null),
    winnerId,
  )
  const isSold = item.status === 4
  const isActive = item.status === 2
  const imageUrl = firstImage(item.images)

  return (
    <div className="auction-detail-page">
      <div className="auction-detail-hero">
        <div
          className="hero-product-image"
          style={imageUrl ? { backgroundImage: `url(${imageUrl})` } : undefined}
        >
          {!imageUrl && <ShopOutlined />}
        </div>
        <div className="hero-content">
          <Button
            type="text"
            icon={<ArrowLeftOutlined />}
            className="back-button"
            onClick={() => navigate('/admin/auctions')}
          >
            返回竞拍管理
          </Button>
          <Space size={10} wrap className="hero-meta">
            <Tag color={status.color}>{status.text}</Tag>
            <Typography.Text type="secondary">
              拍品 ID <Typography.Text copyable={{ text: String(item.id), icon: <CopyOutlined /> }}>{item.id}</Typography.Text>
            </Typography.Text>
          </Space>
          <Typography.Title level={2} className="hero-title">{item.name}</Typography.Title>
          <Typography.Paragraph className="hero-description">
            {item.description || '暂无商品描述，建议补充材质、规格和售后说明。'}
          </Typography.Paragraph>
        </div>
        <div className="hero-price">
          <Typography.Text type="secondary">{isSold ? '最终成交价' : '当前最高价'}</Typography.Text>
          <Typography.Title level={1}>{money(item.currentPrice)}</Typography.Title>
          <Typography.Text type="secondary">共 {item.bidCount || 0} 次出价</Typography.Text>
        </div>
      </div>

      {isSold && !winnerId && (
        <Alert
          className="winner-alert"
          type="warning"
          showIcon
          message="该拍品已标记为成交，但暂未记录胜者 ID"
          description="请检查结算任务或历史数据；页面仍保留成交价和出价记录。"
        />
      )}

      <Row gutter={[16, 16]} className="stat-grid">
        <Col xs={24} sm={12} xl={6}>
          <Card className="stat-card" bordered={false}>
            <Statistic title="报名人数" value={item.registrationCount || 0} suffix="人" prefix={<TeamOutlined />} />
          </Card>
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <Card className="stat-card" bordered={false}>
            <Statistic title="单人保证金" value={item.depositAmount || 0} precision={2} prefix={<DollarOutlined />} />
          </Card>
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <Tooltip title="按报名人数 × 单人保证金估算，实际冻结汇总以后端结算数据为准">
            <Card className="stat-card" bordered={false}>
              <Statistic title="估算冻结保证金" value={estimatedFrozen} precision={2} prefix={<DollarOutlined />} />
            </Card>
          </Tooltip>
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <Card className="stat-card" bordered={false}>
            <Statistic title="竞拍时长" value={item.durationMinutes || 0} suffix="分钟" prefix={<FieldTimeOutlined />} />
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} align="stretch">
        <Col xs={24} xl={16}>
          <Card className="auction-section" title="竞拍概览" bordered={false}>
            <Descriptions column={{ xs: 1, sm: 2 }}>
              <Descriptions.Item label="当前状态"><Tag color={status.color}>{status.text}</Tag></Descriptions.Item>
              <Descriptions.Item label="直播间 ID">{item.roomId}</Descriptions.Item>
              <Descriptions.Item label="起拍价">{money(item.startPrice)}</Descriptions.Item>
              <Descriptions.Item label="加价幅度">{money(item.incrementAmount)}</Descriptions.Item>
              <Descriptions.Item label="封顶价">{item.maxPrice ? money(item.maxPrice) : '无上限'}</Descriptions.Item>
              <Descriptions.Item label="保证金比例">{(Number(item.depositRate || 0.1) * 100).toFixed(2)}%</Descriptions.Item>
              <Descriptions.Item label="延时规则">结束前出价延时 {item.delaySeconds} 秒</Descriptions.Item>
              <Descriptions.Item label="Redis 版本">{item.redisVersion ?? '-'}</Descriptions.Item>
              <Descriptions.Item label="当前领先者">
                <Space size={6}>
                  <UserOutlined />
                  <span>{bidderName(item.currentBidderName, item.currentBidderId)}</span>
                  {item.currentBidderId && <Typography.Text type="secondary">(ID: {item.currentBidderId})</Typography.Text>}
                </Space>
              </Descriptions.Item>
              <Descriptions.Item label="出价次数">{item.bidCount || 0} 次</Descriptions.Item>
            </Descriptions>
          </Card>
        </Col>

        <Col xs={24} xl={8}>
          <Card
            className={`auction-section winner-card ${isSold ? 'winner-card-sold' : ''}`}
            bordered={false}
            title={<Space><TrophyFilled className="winner-icon" />{isSold ? '成交胜者' : isActive ? '当前领先者' : '胜者信息'}</Space>}
          >
            {isSold || isActive ? (
              <div className="winner-content">
                <Avatar size={64} icon={<UserOutlined />} className="winner-avatar" />
                <Typography.Title level={3}>{isSold ? winnerName : bidderName(item.currentBidderName, item.currentBidderId)}</Typography.Title>
                <Typography.Text type="secondary">
                  {isSold ? (winnerId ? `用户 ID：${winnerId}` : '暂无胜者 ID') : (item.currentBidderId ? `用户 ID：${item.currentBidderId}` : '暂无出价人')}
                </Typography.Text>
                {isSold && winnerId && <Tag color="success" icon={<CheckCircleFilled />}>已完成胜者记录</Tag>}
              </div>
            ) : (
              <div className="empty-winner">
                <TrophyFilled />
                <Typography.Text type="secondary">该拍品未产生胜者</Typography.Text>
              </div>
            )}
          </Card>
        </Col>
      </Row>

      <Card className="auction-section timeline-card" title="时间节点" bordered={false}>
        <Timeline
          items={[
            { color: 'blue', dot: <CalendarOutlined />, children: <><Typography.Text strong>开始时间</Typography.Text><br /><Typography.Text type="secondary">{dateTime(item.startTime)}</Typography.Text></> },
            { color: 'orange', dot: <ClockCircleOutlined />, children: <><Typography.Text strong>计划结束</Typography.Text><br /><Typography.Text type="secondary">{dateTime(item.plannedEndTime)}</Typography.Text></> },
            { color: isSold ? 'green' : 'gray', dot: isSold ? <CheckCircleFilled /> : <ClockCircleOutlined />, children: <><Typography.Text strong>实际结束</Typography.Text><br /><Typography.Text type="secondary">{dateTime(item.actualEndTime)}</Typography.Text></> },
          ]}
        />
      </Card>
    </div>
  )
}
