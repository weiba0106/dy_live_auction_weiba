import { useCallback, useEffect, useRef, useState } from 'react'
import { useLocation, useParams } from 'react-router-dom'
import {
  Button,
  Empty,
  InputNumber,
  message,
  Modal,
  Spin,
  Tag,
  Tooltip,
} from 'antd'
import {
  CheckCircleOutlined,
  ClockCircleOutlined,
  CrownOutlined,
  SafetyCertificateOutlined,
  ThunderboltOutlined,
  UsergroupAddOutlined,
} from '@ant-design/icons'
import { auctionApi } from '../../api/business'
import {
  BidRequestTracker,
  auctionAction,
  bidderDisplayName,
  calculateDeposit,
  mergeCommonAuctionSnapshot,
  mergePersonalAuctionDetail,
  shouldApplyRedisVersion,
  stompConnectHeaders,
} from '../../features/auction/model'
import { useAuthStore } from '../../stores/auth'
import { AuctionStatusMap } from '../../types'
import type { AuctionItem, AuctionRegistration, BidResult, LiveRoom } from '../../types'
import './style.css'

interface ApiResult<T> {
  data: T
}

interface RankingEntry {
  rank: number
  userId: number
  amount: number
}

interface AuctionWsMessage {
  type: 'BID' | 'EVENT' | 'ONLINE'
  itemId?: number
  price?: number
  bidder?: string
  bidderId?: number
  count?: number
  sold?: boolean
  status?: number
  version?: number
  event?: 'STARTED' | 'ENDED' | 'CANCELLED' | 'DELAYED' | 'SOLD'
  newEndTime?: string
}

interface StompFrame {
  body: string
}

interface StompClient {
  connect: (
    headers: Record<string, string>,
    onConnect: () => void,
    onError: () => void,
  ) => void
  subscribe: (destination: string, callback: (frame: StompFrame) => void) => void
  disconnect: () => void
}

declare global {
  interface Window {
    SockJS?: new (url: string) => unknown
    Stomp?: { over: (socket: unknown) => StompClient }
  }
}

const money = (amount: number) => Number(amount || 0).toFixed(2)

const unwrap = <T,>(response: unknown) => (response as ApiResult<T>).data

function errorText(error: unknown, fallback: string) {
  if (!error || typeof error !== 'object') return fallback
  const value = error as {
    message?: unknown
    response?: { data?: { message?: unknown } }
  }
  if (typeof value.response?.data?.message === 'string') return value.response.data.message
  return typeof value.message === 'string' ? value.message : fallback
}

function firstImage(images: string) {
  try {
    const parsed: unknown = JSON.parse(images || '[]')
    return Array.isArray(parsed) && typeof parsed[0] === 'string' ? parsed[0] : ''
  } catch {
    return ''
  }
}

function countdown(endTime: string | null) {
  if (!endTime) return '--:--'
  const seconds = Math.max(0, Math.floor((new Date(endTime).getTime() - Date.now()) / 1000))
  if (seconds === 0) return '即将结束'
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`
}

export default function RoomDetailPage() {
  const { roomId } = useParams()
  const room = useLocation().state as LiveRoom | null
  const { isLoggedIn, nickname, token } = useAuthStore()
  const [items, setItems] = useState<AuctionItem[]>([])
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState('')
  const [registering, setRegistering] = useState<Record<number, boolean>>({})
  const [bidModal, setBidModal] = useState<{
    open: boolean
    item: AuctionItem | null
    amount: number
  }>({ open: false, item: null, amount: 0 })
  const [submitting, setSubmitting] = useState(false)
  const [countdowns, setCountdowns] = useState<Record<number, string>>({})
  const [flash, setFlash] = useState<Record<number, boolean>>({})
  const [onlineCount, setOnlineCount] = useState(0)
  const [ranking, setRanking] = useState<Record<number, RankingEntry[]>>({})
  const stompRef = useRef<StompClient | null>(null)
  const bidRequestRef = useRef(new BidRequestTracker())
  const loadRequestRef = useRef(0)

  const loadItems = useCallback(async () => {
    if (!roomId) return
    const requestNumber = ++loadRequestRef.current
    setLoading(true)
    setLoadError('')
    try {
      const response = await auctionApi.listByRoom(Number(roomId))
      const listed = unwrap<AuctionItem[]>(response)
      if (requestNumber === loadRequestRef.current) {
        setItems((currentItems) => listed.map((incoming) => {
          const current = currentItems.find((item) => item.id === incoming.id)
          return current ? mergeCommonAuctionSnapshot(current, incoming) : incoming
        }))
      }
      if (!isLoggedIn()) {
        return
      }
      const personalDetails = await Promise.all(listed.map(async (item) => {
        try {
          return unwrap<AuctionItem>(await auctionApi.detail(item.id))
        } catch {
          return null
        }
      }))
      if (requestNumber === loadRequestRef.current) {
        setItems((currentItems) => currentItems.map((current) => {
          const incoming = personalDetails.find((detail) => detail?.id === current.id)
          return incoming ? mergePersonalAuctionDetail(current, incoming) : current
        }))
      }
    } catch (error) {
      if (requestNumber === loadRequestRef.current) {
        setLoadError(errorText(error, '竞品加载失败，请稍后重试'))
      }
    } finally {
      if (requestNumber === loadRequestRef.current) setLoading(false)
    }
  }, [isLoggedIn, roomId])

  const refreshRanking = useCallback(async (itemId: number) => {
    try {
      const response = await import('../../api/index').then(({ default: api }) =>
        api.get(`/auction/${itemId}/ranking`),
      )
      setRanking((previous) => ({
        ...previous,
        [itemId]: unwrap<RankingEntry[]>(response) || [],
      }))
    } catch {
      // Ranking is supporting information; bidding remains available if it cannot load.
    }
  }, [])

  useEffect(() => {
    const timer = window.setTimeout(() => void loadItems(), 0)
    return () => window.clearTimeout(timer)
  }, [loadItems])

  useEffect(() => {
    items.filter((item) => item.status === 2).forEach((item) => {
      if (!ranking[item.id]) void refreshRanking(item.id)
    })
  }, [items, ranking, refreshRanking])

  useEffect(() => {
    if (!roomId) return
    void import('../../api/index').then(({ default: api }) =>
      api.get(`/rooms/${roomId}/online`),
    ).then((response) => {
      const data = unwrap<{ online?: number }>(response)
      setOnlineCount(data?.online || 0)
    }).catch(() => undefined)
  }, [roomId])

  useEffect(() => {
    const update = () => {
      setCountdowns(Object.fromEntries(
        items
          .filter((item) => item.status === 2)
          .map((item) => [item.id, countdown(item.actualEndTime)]),
      ))
    }
    update()
    const timer = window.setInterval(update, 1000)
    return () => window.clearInterval(timer)
  }, [items])

  const triggerFlash = useCallback((itemId: number) => {
    setFlash((previous) => ({ ...previous, [itemId]: true }))
    window.setTimeout(() => {
      setFlash((previous) => ({ ...previous, [itemId]: false }))
    }, 600)
  }, [])

  useEffect(() => {
    if (!roomId || !window.SockJS || !window.Stomp) return
    let disposed = false
    let reconnectTimer: number | undefined

    const connect = () => {
      if (disposed || !window.SockJS || !window.Stomp) return
      const client = window.Stomp.over(new window.SockJS('/ws'))
      client.connect(stompConnectHeaders(token), () => {
        client.subscribe(`/topic/auction/${roomId}`, (frame) => {
          const data = JSON.parse(frame.body) as AuctionWsMessage
          if (data.type === 'BID' && data.itemId && data.price !== undefined) {
            triggerFlash(data.itemId)
            setItems((previous) => previous.map((item) => {
              if (item.id !== data.itemId) return item
              if (data.version !== undefined
                && !shouldApplyRedisVersion(item.redisVersion, data.version)) return item
              return {
                ...item,
                currentPrice: data.price!,
                currentBidderName: bidderDisplayName(
                  item.currentBidderId,
                  item.currentBidderName,
                  data.bidderId ?? null,
                  data.bidder,
                ),
                currentBidderId: data.bidderId ?? item.currentBidderId,
                bidCount: data.count ?? item.bidCount,
                redisVersion: data.version ?? item.redisVersion,
                status: data.sold ? 4 : (data.status ?? item.status),
              }
            }))
            setBidModal((previous) => {
              const item = previous.item
              if (!item || item.id !== data.itemId) return previous
              if (data.version !== undefined
                && !shouldApplyRedisVersion(item.redisVersion, data.version)) return previous
              return {
                ...previous,
                item: {
                  ...item,
                  currentPrice: data.price!,
                  currentBidderName: bidderDisplayName(
                    item.currentBidderId,
                    item.currentBidderName,
                    data.bidderId ?? null,
                    data.bidder,
                  ),
                  currentBidderId: data.bidderId ?? item.currentBidderId,
                  bidCount: data.count ?? item.bidCount,
                  redisVersion: data.version ?? item.redisVersion,
                  status: data.sold ? 4 : (data.status ?? item.status),
                },
              }
            })
            void refreshRanking(data.itemId)
            return
          }
          if (data.type === 'ONLINE') {
            setOnlineCount(data.count || 0)
            return
          }
          if (data.type !== 'EVENT') return
          if (data.event === 'DELAYED' && data.itemId && data.newEndTime) {
            message.info('有人在结束前出价，竞拍已延时')
            setItems((previous) => previous.map((item) => {
              if (item.id !== data.itemId) return item
              if (data.version !== undefined
                && !shouldApplyRedisVersion(item.redisVersion, data.version)) return item
              return {
                ...item,
                actualEndTime: data.newEndTime!,
                redisVersion: data.version ?? item.redisVersion,
              }
            }))
          } else {
            if (data.event === 'SOLD') message.success('竞拍已成交')
            if (data.event === 'ENDED') message.info('竞拍已结束')
            if (data.event === 'CANCELLED') message.warning('竞拍已取消')
            void loadItems()
          }
        })
      }, () => {
        if (!disposed) reconnectTimer = window.setTimeout(connect, 3000)
      })
      stompRef.current = client
    }

    connect()
    return () => {
      disposed = true
      if (reconnectTimer) window.clearTimeout(reconnectTimer)
      try {
        stompRef.current?.disconnect()
      } catch {
        // Connection may already be closed.
      }
    }
  }, [loadItems, refreshRanking, roomId, token, triggerFlash])

  const handleRegister = async (item: AuctionItem) => {
    if (!isLoggedIn()) {
      message.warning('请先登录后报名')
      return
    }
    setRegistering((previous) => ({ ...previous, [item.id]: true }))
    try {
      const registration = unwrap<AuctionRegistration>(await auctionApi.register(item.id))
      setItems((previous) => previous.map((current) => current.id === item.id ? {
        ...current,
        registered: true,
        registrationStatus: registration.status,
        depositRate: registration.depositRate,
        depositAmount: registration.depositAmount,
      } : current))
      try {
        const detail = unwrap<AuctionItem>(await auctionApi.detail(item.id))
        setItems((previous) => previous.map((current) =>
          current.id === item.id ? mergePersonalAuctionDetail(current, detail) : current,
        ))
      } catch {
        // Registration is authoritative even if refreshing the aggregate count fails.
      }
      message.success(`报名成功，已冻结 ¥${money(registration.depositAmount)} 保证金`)
    } catch (error) {
      message.error(errorText(error, '报名失败，请稍后重试'))
    } finally {
      setRegistering((previous) => ({ ...previous, [item.id]: false }))
    }
  }

  const openBidModal = (item: AuctionItem) => {
    if (!isLoggedIn()) {
      message.warning('请先登录后出价')
      return
    }
    if (!item.registered) {
      message.warning('竞拍开始前需先报名并冻结保证金')
      return
    }
    setBidModal({
      open: true,
      item,
      amount: Number((item.currentPrice + item.incrementAmount).toFixed(2)),
    })
  }

  const closeBidModal = () => {
    if (submitting) return
    bidRequestRef.current.settle()
    setBidModal({ open: false, item: null, amount: 0 })
  }

  const handleBid = async () => {
    if (!bidModal.item) return
    const item = bidModal.item
    const minimum = Number((item.currentPrice + item.incrementAmount).toFixed(2))
    if (bidModal.amount < minimum) {
      message.warning(`出价不能低于 ¥${money(minimum)}`)
      return
    }

    const requestId = bidRequestRef.current.current()
    setSubmitting(true)
    try {
      const result = unwrap<BidResult>(
        await auctionApi.bid(item.id, bidModal.amount, requestId),
      )
      triggerFlash(item.id)
      setItems((previous) => previous.map((current) => {
        if (current.id !== item.id) return current
        if (!shouldApplyRedisVersion(current.redisVersion, result.version)) return current
        return {
          ...current,
          currentPrice: result.amount,
          currentBidderId: result.userId,
          currentBidderName: bidderDisplayName(
            current.currentBidderId,
            current.currentBidderName,
            result.userId,
            nickname,
          ),
          bidCount: result.bidCount,
          actualEndTime: result.actualEndTime,
          redisVersion: result.version,
          status: result.sold ? 4 : current.status,
        }
      }))
      if (result.delayed) message.info('出价成功，竞拍结束时间已延长')
      else message.success(result.duplicate ? '该次出价已受理' : '出价成功')
      setBidModal({ open: false, item: null, amount: 0 })
      void refreshRanking(item.id)
    } catch (error) {
      message.error(errorText(error, '出价失败，请稍后重试'))
    } finally {
      bidRequestRef.current.settle()
      setSubmitting(false)
    }
  }

  const activeCount = items.filter((item) => item.status === 2).length

  if (loading) {
    return (
      <div className="auction-room auction-room--loading">
        <Spin size="large" />
        <span>正在加载竞品与报名状态…</span>
      </div>
    )
  }

  return (
    <main className="auction-room">
      <section className="auction-hero">
        {room?.videoUrl ? (
          <video
            className="auction-video"
            src={room.videoUrl}
            controls
            autoPlay
            loop
            muted
            playsInline
            onError={() => message.warning('直播画面加载失败，请稍后重试')}
          />
        ) : (
          <div className="auction-video auction-video--empty">
            <span>LIVE</span>
            <strong>直播画面准备中</strong>
          </div>
        )}
        <div className="auction-hero__overlay">
          <div>
            <span className="auction-kicker">直播竞拍</span>
            <h1>{room?.title || '直播间'}</h1>
            <p>{room?.notice || '报名冻结保证金，竞拍开始后即可实时出价。'}</p>
          </div>
          <div className="auction-live-pill">
            <span className="auction-live-dot" />
            {onlineCount} 人围观
          </div>
        </div>
      </section>

      <section className="auction-content">
        <header className="auction-section-heading">
          <div>
            <span>竞拍清单</span>
            <h2>{activeCount > 0 ? `${activeCount} 件正在竞拍` : '查看报名与竞拍状态'}</h2>
          </div>
          <Tag color={activeCount > 0 ? 'red' : 'default'}>{items.length} 件竞品</Tag>
        </header>

        {loadError ? (
          <div className="auction-error">
            <span>{loadError}</span>
            <Button onClick={() => void loadItems()}>重新加载</Button>
          </div>
        ) : items.length === 0 ? (
          <Empty description="暂无竞拍商品" image={Empty.PRESENTED_IMAGE_SIMPLE} />
        ) : (
          <div className="auction-list">
            {items.map((item) => {
              const status = AuctionStatusMap[item.status] || { text: '未知状态', color: 'default' }
              const isPending = item.status === 1
              const isActive = item.status === 2
              const depositAmount = item.depositAmount
                ?? calculateDeposit(item.startPrice, item.depositRate ?? 0.1)
              const action = auctionAction({
                status: item.status,
                registered: item.registered,
                depositAmount,
              })
              const imageUrl = firstImage(item.images)
              const currentCountdown = countdowns[item.id]
              const urgent = currentCountdown?.startsWith('0:') || currentCountdown === '即将结束'

              return (
                <article className={`auction-card ${isActive ? 'auction-card--active' : ''}`} key={item.id}>
                  <div className="auction-card__main">
                    <div
                      className="auction-card__image"
                      style={imageUrl ? { backgroundImage: `url(${imageUrl})` } : undefined}
                      aria-label={imageUrl ? `${item.name} 商品图` : '暂无商品图'}
                    >
                      {!imageUrl && <span>竞品</span>}
                    </div>

                    <div className="auction-card__summary">
                      <div className="auction-card__title">
                        <h3>{item.name}</h3>
                        <Tag color={status.color}>{status.text}</Tag>
                        {item.registered && (
                          <Tag icon={<CheckCircleOutlined />} color="success">已报名</Tag>
                        )}
                      </div>
                      <p>{item.description || '等待商家补充竞品说明'}</p>
                      <div className="auction-price-row">
                        <div>
                          <span>{isPending ? '起拍价' : item.status === 4 ? '成交价' : '当前价'}</span>
                          <strong className={flash[item.id] ? 'price-flash' : ''}>
                            ¥{money(isPending ? item.startPrice : item.currentPrice)}
                          </strong>
                        </div>
                        <div>
                          <span>加价幅度</span>
                          <b>¥{money(item.incrementAmount)}</b>
                        </div>
                        <div>
                          <span>有效出价</span>
                          <b>{item.bidCount || 0} 次</b>
                        </div>
                        {isActive && (
                          <div>
                            <span>剩余时间</span>
                            <b className={urgent ? 'countdown-urgent' : 'countdown'}>
                              <ClockCircleOutlined /> {currentCountdown || '--:--'}
                            </b>
                          </div>
                        )}
                      </div>
                    </div>

                    {isActive && (
                      <Tooltip title={!item.registered ? '只有已报名用户可以参与本场竞拍' : undefined}>
                        <Button
                          className="auction-bid-button"
                          type="primary"
                          size="large"
                          icon={<ThunderboltOutlined />}
                          disabled={action.disabled}
                          onClick={() => openBidModal(item)}
                        >
                          {action.label}
                        </Button>
                      </Tooltip>
                    )}
                    {item.status === 4 && item.currentBidderName && (
                      <Tag icon={<CrownOutlined />} color="gold">{item.currentBidderName}</Tag>
                    )}
                  </div>

                  {isPending && (
                    <div className="registration-panel">
                      <div className="registration-panel__heading">
                        <div>
                          <span className="registration-eyebrow">报名开放中</span>
                          <h4>先冻结保证金，开拍后才能出价</h4>
                        </div>
                        <Button
                          type="primary"
                          size="large"
                          icon={item.registered ? <CheckCircleOutlined /> : <SafetyCertificateOutlined />}
                          loading={registering[item.id]}
                          disabled={action.disabled}
                          onClick={() => void handleRegister(item)}
                        >
                          {action.label}
                        </Button>
                      </div>
                      <div className="registration-metrics">
                        <div>
                          <span><SafetyCertificateOutlined /> 保证金</span>
                          <strong>¥{money(depositAmount)}</strong>
                          <small>起拍价 × {Math.round((item.depositRate ?? 0.1) * 100)}%</small>
                        </div>
                        <div>
                          <span><UsergroupAddOutlined /> 报名人数</span>
                          <strong>{item.registrationCount || 0} 人</strong>
                          <small>开始竞拍后关闭报名</small>
                        </div>
                        <div>
                          <span><CheckCircleOutlined /> 资金规则</span>
                          <strong>全程有保障</strong>
                          <small>未中标退回 / 中标抵扣 / 超时罚没</small>
                        </div>
                      </div>
                    </div>
                  )}

                  {isActive && (
                    <div className="auction-card__footer">
                      <span className={item.registered ? 'eligible' : 'ineligible'}>
                        {item.registered
                          ? `已报名 · ¥${money(depositAmount)} 保证金冻结中`
                          : '未报名，本场竞拍不可出价'}
                      </span>
                      {ranking[item.id]?.length > 0 && (
                        <div className="auction-ranking">
                          {ranking[item.id].slice(0, 3).map((entry) => (
                            <span key={entry.userId}>
                              #{entry.rank} ¥{money(entry.amount)}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>
                  )}
                </article>
              )
            })}
          </div>
        )}
      </section>

      <Modal
        className="auction-bid-modal"
        title={null}
        open={bidModal.open}
        onCancel={closeBidModal}
        footer={null}
        width={400}
        centered
        destroyOnHidden
      >
        {bidModal.item && (
          <div className="bid-dialog">
            <span className="bid-dialog__eyebrow">Redis 实时裁决</span>
            <h3>确认出价</h3>
            <p>{bidModal.item.name}</p>
            <div className="bid-dialog__price">
              <span>当前最高价</span>
              <strong>¥{money(bidModal.item.currentPrice)}</strong>
            </div>
            <label htmlFor="bid-amount">
              本次出价
              <small>最低 ¥{money(bidModal.item.currentPrice + bidModal.item.incrementAmount)}</small>
            </label>
            <InputNumber
              id="bid-amount"
              value={bidModal.amount}
              onChange={(value) => {
                if (value !== null) setBidModal((previous) => ({ ...previous, amount: value }))
              }}
              min={Number((bidModal.item.currentPrice + bidModal.item.incrementAmount).toFixed(2))}
              max={bidModal.item.maxPrice ?? undefined}
              step={bidModal.item.incrementAmount}
              precision={2}
              prefix="¥"
              size="large"
            />
            <div className="bid-dialog__note">
              裁决成功后价格会立即更新，出价记录将由 Redis Stream 异步落库。
            </div>
            <Button
              type="primary"
              size="large"
              block
              loading={submitting}
              onClick={() => void handleBid()}
            >
              确认出价 ¥{money(bidModal.amount)}
            </Button>
          </div>
        )}
      </Modal>
    </main>
  )
}
