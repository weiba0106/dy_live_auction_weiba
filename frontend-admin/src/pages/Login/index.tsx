import { useEffect } from 'react'
import { Button, Form, Input, Tabs, message } from 'antd'
import { CrownOutlined } from '@ant-design/icons'
import { useNavigate } from 'react-router-dom'
import { useAuthStore } from '../../stores/auth'
import { authApi } from '../../api/auth'
import type { LoginRequest, LoginResponse } from '../../types'
import './style.css'

interface RegisterForm {
  username: string
  password: string
  nickname: string
}

interface ApiResult<T> {
  data: T
}

function errorText(error: unknown, fallback: string) {
  if (!error || typeof error !== 'object') return fallback
  const value = error as { message?: unknown; response?: { data?: { message?: unknown } } }
  if (typeof value.response?.data?.message === 'string') return value.response.data.message
  return typeof value.message === 'string' ? value.message : fallback
}

export default function LoginPage() {
  const navigate = useNavigate()
  const setAuth = useAuthStore((state) => state.setAuth)
  const loggedIn = useAuthStore((state) => Boolean(state.token))

  useEffect(() => {
    if (loggedIn) navigate('/admin/auctions')
  }, [loggedIn, navigate])

  const acceptMerchant = (response: unknown) => {
    const user = (response as ApiResult<LoginResponse>).data
    if (user.role !== 1) {
      message.error('此账号为普通用户，请使用移动端参与竞拍')
      return
    }
    setAuth(user.token, user.userId, user.nickname, user.role)
    message.success('登录成功')
    navigate('/admin/auctions')
  }

  const onLogin = async (values: LoginRequest) => {
    try {
      acceptMerchant(await authApi.login(values))
    } catch (error: unknown) {
      message.error(errorText(error, '登录失败'))
    }
  }

  const onRegister = async (values: RegisterForm) => {
    try {
      acceptMerchant(await authApi.register({ ...values, role: 1 }))
    } catch (error: unknown) {
      message.error(errorText(error, '注册失败'))
    }
  }

  return (
    <main className="merchant-login-page">
      <section className="merchant-login-card">
        <div className="merchant-login-brand">
          <span><CrownOutlined /></span>
          <h1>雅拍商家中心</h1>
          <p>管理直播、竞拍成交与订单履约</p>
        </div>
        <Tabs
        items={[
          {
            key: 'login',
            label: '登录',
            children: (
              <Form<LoginRequest> onFinish={onLogin}>
                <Form.Item name="username" rules={[{ required: true, message: '请输入用户名' }]}>
                  <Input placeholder="用户名" />
                </Form.Item>
                <Form.Item name="password" rules={[{ required: true, message: '请输入密码' }]}>
                  <Input.Password placeholder="密码" />
                </Form.Item>
                <Button type="primary" htmlType="submit" block>登录</Button>
              </Form>
            ),
          },
          {
            key: 'register',
            label: '注册',
            children: (
              <Form<RegisterForm> onFinish={onRegister}>
                <Form.Item name="username" rules={[{ required: true }]}>
                  <Input placeholder="用户名" />
                </Form.Item>
                <Form.Item name="password" rules={[{ required: true }]}>
                  <Input.Password placeholder="密码" />
                </Form.Item>
                <Form.Item name="nickname" rules={[{ required: true }]}>
                  <Input placeholder="昵称" />
                </Form.Item>
                <Button type="primary" htmlType="submit" block>注册主播账号</Button>
              </Form>
            ),
          },
        ]}
        />
      </section>
    </main>
  )
}
