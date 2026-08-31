import { useEffect, useState } from 'react'
import { Row, Col, Spin, Empty, Badge } from 'antd'
import { CrownOutlined, EyeFilled, RightOutlined } from '@ant-design/icons'
import { useNavigate } from 'react-router-dom'
import { roomApi } from '../../api/business'
import type { LiveRoom } from '../../types'
import './style.css'

interface ApiResult<T> {
  data: T
}

export default function RoomsPage() {
  const [rooms, setRooms] = useState<LiveRoom[]>([])
  const [loading, setLoading] = useState(true)
  const navigate = useNavigate()

  const load = () => {
    roomApi.list()
      .then((response) => setRooms((response as unknown as ApiResult<LiveRoom[]>).data || []))
      .finally(() => setLoading(false))
  }

  useEffect(() => { load() }, [])

  useEffect(() => {
    const timer = setInterval(() => {
      roomApi.list().then((response) => {
        const data = (response as unknown as ApiResult<LiveRoom[]>).data || []
        setRooms((previous) => previous.map((room) => {
          const fresh = data.find((candidate) => candidate.id === room.id)
          return fresh ? { ...room, online: fresh.online } : room
        }))
      }).catch(() => {})
    }, 5000)
    return () => clearInterval(timer)
  }, [])

  if (loading) {
    return (
      <div className="rooms-loading">
        <Spin size="large" />
        <span>正在为你寻找精彩拍场…</span>
      </div>
    )
  }

  return (
    <main className="rooms-page">
      <header className="rooms-heading">
        <div>
          <span className="rooms-eyebrow">CURATED LIVE AUCTIONS</span>
          <h1>正在直播的精品拍场</h1>
          <p>进入直播间，查看拍品详情、保证金规则并参与实时竞价。</p>
        </div>
        <Badge className="rooms-count" count={`${rooms.length} 个拍场`} />
      </header>

      {rooms.length === 0 ? (
        <Empty description="暂无直播中的拍场" image={Empty.PRESENTED_IMAGE_SIMPLE} className="rooms-empty" />
      ) : (
        <Row gutter={[18, 18]}>
          {rooms.map((room) => (
            <Col key={room.id} xs={24} sm={12} lg={8} xl={6}>
              <article
                className="room-card"
                onClick={() => navigate(`/room/${room.id}`, { state: room })}
              >
                <div className="room-card__cover">
                  {room.coverImage ? (
                    <img src={room.coverImage} alt={room.title} />
                  ) : (
                    <div className="room-card__placeholder">
                      <CrownOutlined />
                      <span>精品拍场</span>
                    </div>
                  )}
                  <div className="room-card__live"><span />直播中</div>
                  <div className="room-card__audience"><EyeFilled /> {room.online || 0} 人围观</div>
                </div>
                <div className="room-card__body">
                  <div>
                    <h2>{room.title}</h2>
                    <p>{room.notice || '主播正在介绍本场精选拍品'}</p>
                  </div>
                  <span className="room-card__enter"><RightOutlined /></span>
                </div>
              </article>
            </Col>
          ))}
        </Row>
      )}
    </main>
  )
}
