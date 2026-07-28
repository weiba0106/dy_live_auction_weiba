import { useEffect, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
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
import { auctionApi } from '../../api/business'
import { calculateDeposit, canEditRules } from '../../features/auction/model'
import type { AuctionFormValues, AuctionItem } from '../../types'

interface ApiResult<T> {
  data: T
}

function errorText(error: unknown, fallback: string) {
  if (!error || typeof error !== 'object') return fallback
  const value = error as { message?: unknown; response?: { data?: { message?: unknown } } }
  if (typeof value.response?.data?.message === 'string') return value.response.data.message
  return typeof value.message === 'string' ? value.message : fallback
}

export default function AuctionEditPage() {
  const { id } = useParams()
  const navigate = useNavigate()
  const [form] = Form.useForm<AuctionFormValues>()
  const [loading, setLoading] = useState(false)
  const [item, setItem] = useState<AuctionItem | null>(null)
  const startPrice = Form.useWatch('startPrice', form) ?? item?.startPrice ?? 0

  useEffect(() => {
    if (!id) return
    let active = true
    auctionApi.detail(Number(id)).then((response: unknown) => {
      if (!active) return
      const detail = (response as ApiResult<AuctionItem>).data
      if (detail.status !== 1) {
        message.warning('只有报名阶段的竞拍可以修改')
        navigate('/admin/auctions')
        return
      }
      setItem(detail)
      form.setFieldsValue(detail)
    }).catch((error: unknown) => {
      if (active) message.error(errorText(error, '竞品加载失败'))
    })
    return () => { active = false }
  }, [form, id, navigate])

  const onFinish = async (values: AuctionFormValues) => {
    if (!id) return
    setLoading(true)
    try {
      await auctionApi.update(Number(id), values)
      message.success('修改成功')
      navigate('/admin/auctions')
    } catch (error: unknown) {
      message.error(errorText(error, '修改失败'))
    } finally {
      setLoading(false)
    }
  }

  if (!item) return null
  const rulesLocked = !canEditRules(item)

  return (
    <Card title="修改竞拍" style={{ maxWidth: 760, margin: '0 auto' }}>
      <Alert
        type={rulesLocked ? 'warning' : 'info'}
        showIcon
        message={rulesLocked ? '竞拍规则已锁定' : '竞拍规则仍可修改'}
        description={rulesLocked
          ? `已有 ${item.registrationCount} 人报名并冻结保证金。为保证报名资金规则一致，仅可修改名称、描述和图片。`
          : '首次报名后，起拍价与竞拍规则将自动锁定。'}
        style={{ marginBottom: 20 }}
      />
      <Form<AuctionFormValues> form={form} onFinish={onFinish} layout="vertical">
        <Row gutter={16}>
          <Col xs={24} md={16}>
            <Form.Item name="name" label="商品名称" rules={[{ required: true }]}>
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
            <Form.Item name="startPrice" label="起拍价">
              <InputNumber disabled={rulesLocked} style={{ width: '100%' }} min={0.1} precision={2} prefix="¥" />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="incrementAmount" label="加价幅度" rules={[{ required: true }]}>
              <InputNumber disabled={rulesLocked} style={{ width: '100%' }} min={0.01} precision={2} prefix="¥" />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="maxPrice" label="封顶价（可留空）">
              <InputNumber disabled={rulesLocked} style={{ width: '100%' }} min={0.11} precision={2} prefix="¥" />
            </Form.Item>
          </Col>
        </Row>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="durationMinutes" label="竞拍时长" rules={[{ required: true }]}>
              <Select disabled={rulesLocked} options={[5, 10, 15, 30, 60].map((value) => ({ value, label: `${value} 分钟` }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="delaySeconds" label="临近结束延时">
              <Select disabled={rulesLocked} options={[10, 15, 20, 25, 30].map((value) => ({ value, label: `${value} 秒` }))} />
            </Form.Item>
          </Col>
        </Row>
        <Button type="primary" htmlType="submit" loading={loading} block size="large">
          保存修改
        </Button>
      </Form>
    </Card>
  )
}
