import { useCallback, useEffect, useState } from 'react'
import { Button, Card, Descriptions, Form, Input, Tag, message } from 'antd'
import { roomApi } from '../../api/business'
import { RoomStatusMap } from '../../types'
import type { LiveRoom, RoomCreateValues } from '../../types'

interface ApiResult<T> {
  data: T
}

function errorText(error: unknown, fallback: string) {
  if (!error || typeof error !== 'object') return fallback
  const value = error as { message?: unknown; response?: { data?: { message?: unknown } } }
  if (typeof value.response?.data?.message === 'string') return value.response.data.message
  return typeof value.message === 'string' ? value.message : fallback
}

export default function RoomPage() {
  const [room, setRoom] = useState<LiveRoom | null>(null)
  const [loading, setLoading] = useState(false)

  const loadRoom = useCallback(async () => {
    try {
      const response = await roomApi.getMyRoom()
      const loadedRoom = (response as unknown as ApiResult<LiveRoom | null>).data
      if (loadedRoom) setRoom(loadedRoom)
    } catch {
      // A merchant may legitimately not have a room yet.
    }
  }, [])

  useEffect(() => {
    const timer = window.setTimeout(loadRoom, 0)
    return () => window.clearTimeout(timer)
  }, [loadRoom])

  const handleCreate = async (values: RoomCreateValues) => {
    setLoading(true)
    try {
      const response = await roomApi.create(values)
      setRoom((response as unknown as ApiResult<LiveRoom>).data)
      message.success('直播间已创建')
    } catch (error: unknown) {
      message.error(errorText(error, '创建失败'))
    } finally {
      setLoading(false)
    }
  }

  const handleStart = async () => {
    if (!room) return
    await roomApi.start(room.id)
    message.success('开播成功')
    await loadRoom()
  }

  const handleStop = async () => {
    if (!room) return
    await roomApi.stop(room.id)
    message.success('已下播')
    await loadRoom()
  }

  const handleVideoUpdate = async () => {
    if (!room) return
    const url = window.prompt('请输入新的视频 URL（.mp4 直链）', room.videoUrl || '')
    if (!url) return
    try {
      await roomApi.update(room.id, url)
      message.success('视频地址已更新')
      await loadRoom()
    } catch (error: unknown) {
      message.error(errorText(error, '更新失败'))
    }
  }

  if (!room) {
    return (
      <Card title="创建直播间" style={{ maxWidth: 500 }}>
        <div style={{ color: '#999', marginBottom: 12 }}>首次使用请先创建直播间</div>
        <Form<RoomCreateValues> onFinish={handleCreate} layout="vertical">
          <Form.Item name="title" label="直播间标题" rules={[{ required: true }]}>
            <Input placeholder="如：老王翡翠专场" />
          </Form.Item>
          <Form.Item name="coverImage" label="封面图 URL">
            <Input placeholder="https://..." />
          </Form.Item>
          <Form.Item name="videoUrl" label="直播视频 URL" help="支持 .mp4 等直链，若无法播放请检查地址或更换 CDN 地址">
            <Input placeholder="http://vjs.zencdn.net/v/oceans.mp4" />
          </Form.Item>
          <Form.Item name="notice" label="公告">
            <Input.TextArea rows={3} />
          </Form.Item>
          <Button type="primary" htmlType="submit" loading={loading} block>创建直播间</Button>
        </Form>
      </Card>
    )
  }

  const status = RoomStatusMap[room.status]
  return (
    <div>
      <Descriptions title="我的直播间" column={2} bordered>
        <Descriptions.Item label="标题">{room.title}</Descriptions.Item>
        <Descriptions.Item label="状态"><Tag color={status?.color}>{status?.text || '未知'}</Tag></Descriptions.Item>
        <Descriptions.Item label="封面">{room.coverImage || '未设置'}</Descriptions.Item>
        <Descriptions.Item label="视频地址">{room.videoUrl || '未设置'}</Descriptions.Item>
        <Descriptions.Item label="公告" span={2}>{room.notice || '无'}</Descriptions.Item>
      </Descriptions>
      <div style={{ marginTop: 16, display: 'flex', gap: 12 }}>
        {(room.status === 1 || room.status === 3) && (
          <Button type="primary" onClick={handleStart}>开播</Button>
        )}
        {room.status === 2 && <Button danger onClick={handleStop}>下播</Button>}
      </div>
      <Button type="link" style={{ marginTop: 12 }} onClick={handleVideoUpdate}>
        修改视频地址
      </Button>
      {room.videoUrl && (
        <div style={{ marginTop: 16 }}>
          <h4>视频预览</h4>
          <video
            src={room.videoUrl}
            controls
            loop
            muted
            playsInline
            style={{ width: '100%', maxWidth: 480, borderRadius: 8, background: '#000' }}
          />
        </div>
      )}
    </div>
  )
}
