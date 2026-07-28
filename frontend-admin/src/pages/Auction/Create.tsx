import { useEffect, useState } from 'react'
import {
  Alert,
  Button,
  Card,
  Col,
  Form,
  Input,
  InputNumber,
  Row,
  Select,
  Statistic,
  message,
} from 'antd'
import { useNavigate } from 'react-router-dom'
import { auctionApi, roomApi } from '../../api/business'
import { calculateDeposit } from '../../features/auction/model'
import type { AuctionFormValues, LiveRoom } from '../../types'

interface ApiResult<T> {
  data: T
}

function errorText(error: unknown, fallback: string) {
  if (!error || typeof error !== 'object') return fallback
  const value = error as { message?: unknown; response?: { data?: { message?: unknown } } }
  if (typeof value.response?.data?.message === 'string') return value.response.data.message
  return typeof value.message === 'string' ? value.message : fallback
}

export default function AuctionCreatePage() {
  const [form] = Form.useForm<AuctionFormValues>()
  const [loading, setLoading] = useState(false)
  const [roomStatus, setRoomStatus] = useState<number | null>(null)
  const [roomId, setRoomId] = useState<number | null>(null)
  const navigate = useNavigate()
  const startPrice = Form.useWatch('startPrice', form) ?? 0

  useEffect(() => {
    let active = true
    roomApi.getMyRoom().then((response: unknown) => {
      if (!active) return
      const room = (response as ApiResult<LiveRoom>).data
      setRoomId(room.id)
      setRoomStatus(room.status)
    }).catch(() => {
      if (active) message.warning('尚未获取到直播间信息')
    })
    return () => { active = false }
  }, [])

  const onFinish = async (values: AuctionFormValues) => {
    if (!roomId) { message.error('请先创建直播间'); return }
    if (roomStatus !== 2) { message.error('请先开播'); return }
    setLoading(true)
    try {
      await auctionApi.create({ ...values, roomId })
      message.success('竞品发布成功，竞拍信息已预热')
      navigate('/admin/auctions')
    } catch (error: unknown) {
      message.error(errorText(error, '发布失败'))
    } finally {
      setLoading(false)
    }
  }

  return (
    <Card title="发布竞拍" style={{ maxWidth: 760, margin: '0 auto' }}>
      <Alert
        type="info"
        showIcon
        message="报名保证金固定为起拍价的 10%"
        description="首次用户报名后，起拍价、加价幅度、封顶价、时长和延时规则将锁定。"
        style={{ marginBottom: 20 }}
      />
      <Form<AuctionFormValues>
        form={form}
        onFinish={onFinish}
        layout="vertical"
        initialValues={{ startPrice: 0.1, delaySeconds: 10, durationMinutes: 10 }}
      >
        <Row gutter={16}>
          <Col xs={24} md={16}>
            <Form.Item name="name" label="商品名称" rules={[{ required: true, message: '请输入商品名称' }]}>
              <Input />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Card size="small" style={{ background: '#fafafa' }}>
              <Statistic
                title="单人报名保证金（10%）"
                value={calculateDeposit(Number(startPrice))}
                precision={2}
                prefix="¥"
              />
            </Card>
          </Col>
        </Row>
        <Form.Item name="description" label="商品描述">
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="images" label="图片 URL">
          <Input placeholder="https://..." />
        </Form.Item>
        <Row gutter={16}>
          <Col xs={24} md={8}>
            <Form.Item name="startPrice" label="起拍价" rules={[{ required: true }]}>
              <InputNumber style={{ width: '100%' }} min={0.1} precision={2} prefix="¥" />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="incrementAmount" label="加价幅度" rules={[{ required: true }]}>
              <InputNumber style={{ width: '100%' }} min={0.01} precision={2} prefix="¥" />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="maxPrice" label="封顶价（可留空）">
              <InputNumber style={{ width: '100%' }} min={0.11} precision={2} prefix="¥" />
            </Form.Item>
          </Col>
        </Row>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="durationMinutes" label="竞拍时长" rules={[{ required: true }]}>
              <Select options={[5, 10, 15, 30, 60].map((value) => ({ value, label: `${value} 分钟` }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="delaySeconds" label="临近结束延时">
              <Select options={[10, 15, 20, 25, 30].map((value) => ({ value, label: `${value} 秒` }))} />
            </Form.Item>
          </Col>
        </Row>
        <Button type="primary" htmlType="submit" loading={loading} block size="large">
          发布竞拍并预热
        </Button>
      </Form>
    </Card>
  )
}
