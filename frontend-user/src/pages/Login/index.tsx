import { useEffect } from 'react'
import { Tabs, Form, Input, Button, message } from 'antd'
import { useNavigate } from 'react-router-dom'
import { useAuthStore } from '../../stores/auth'
import { authApi } from '../../api/auth'

interface LoginValues {
  username: string
  password: string
}

interface RegisterValues extends LoginValues {
  nickname: string
}

interface AuthResult {
  data: {
    token: string
    userId: number
    nickname: string
    role: number
  }
}

function errorText(error: unknown, fallback: string) {
  if (!error || typeof error !== 'object') return fallback
  const value = error as {
    message?: unknown
    response?: { data?: { message?: unknown } }
  }
  if (typeof value.response?.data?.message === 'string') return value.response.data.message
  return typeof value.message === 'string' ? value.message : fallback
}

export default function LoginPage() {
  const navigate = useNavigate()
  const { setAuth, isLoggedIn } = useAuthStore()

  useEffect(() => {
    if (isLoggedIn()) navigate('/')
  }, [isLoggedIn, navigate])

  const onLogin = async (values: LoginValues) => {
    try {
      const res = await authApi.login(values) as unknown as AuthResult
      setAuth(res.data.token, res.data.userId, res.data.nickname, res.data.role)
      message.success('欢迎回来 👋')
      navigate('/')
    } catch (error: unknown) {
      message.error(errorText(error, '登录失败'))
    }
  }

  const onRegister = async (values: RegisterValues) => {
    try {
      const res = await authApi.register({ ...values, role: 2 }) as unknown as AuthResult
      setAuth(res.data.token, res.data.userId, res.data.nickname, res.data.role)
      message.success('注册成功 🎉')
      navigate('/')
    } catch (error: unknown) {
      message.error(errorText(error, '注册失败'))
    }
  }

  return (
    <div style={{
      minHeight: 'calc(100vh - 56px)', display: 'flex',
      alignItems: 'center', justifyContent: 'center',
      padding: 20,
      background: 'radial-gradient(ellipse at 50% 0%, rgba(217,181,111,0.18) 0%, transparent 58%)',
    }}>
      <div style={{
        width: 380, background: 'rgba(255,254,250,0.92)', backdropFilter: 'blur(20px)',
        borderRadius: 20, padding: '36px 32px',
        border: '1px solid #e2dbcf',
        boxShadow: '0 20px 60px rgba(27,48,62,0.1)',
      }}>
        <div style={{ textAlign: 'center', marginBottom: 32 }}>
          <div style={{
            width: 56, height: 56, borderRadius: 16, margin: '0 auto 16px',
            border: '1px solid rgba(181,139,73,.32)',
            background: 'linear-gradient(145deg, #173b52 0%, #0d293f 100%)',
            color: '#d5b16c', display: 'flex', alignItems: 'center', justifyContent: 'center', fontSize: 25,
          }}>♛</div>
          <div style={{ fontFamily: 'Georgia, "Songti SC", serif', fontSize: 22, fontWeight: 700, color: '#153046', marginBottom: 4 }}>雅拍</div>
          <div style={{ fontSize: 13, color: '#7d878e' }}>发现珍品，理性竞拍</div>
        </div>

        <Tabs
          centered
          items={[
            {
              key: 'login', label: '登录',
              children: (
                <Form onFinish={onLogin} layout="vertical">
                  <Form.Item name="username" rules={[{ required: true, message: '请输入用户名' }]}>
                    <Input placeholder="用户名" size="large" style={{ borderRadius: 10, height: 44 }} />
                  </Form.Item>
                  <Form.Item name="password" rules={[{ required: true, message: '请输入密码' }]}>
                    <Input.Password placeholder="密码" size="large" style={{ borderRadius: 10, height: 44 }} />
                  </Form.Item>
                  <Button type="primary" htmlType="submit" size="large" block
                    style={{ borderRadius: 12, height: 46, fontWeight: 600, fontSize: 15, background: 'linear-gradient(135deg, #28745a 0%, #3e8469 100%)', border: 'none' }}>
                    登录
                  </Button>
                </Form>
              ),
            },
            {
              key: 'register', label: '注册',
              children: (
                <Form onFinish={onRegister} layout="vertical">
                  <Form.Item name="username" rules={[{ required: true }]}>
                    <Input placeholder="用户名" size="large" style={{ borderRadius: 10, height: 44 }} />
                  </Form.Item>
                  <Form.Item name="password" rules={[{ required: true }]}>
                    <Input.Password placeholder="密码" size="large" style={{ borderRadius: 10, height: 44 }} />
                  </Form.Item>
                  <Form.Item name="nickname" rules={[{ required: true }]}>
                    <Input placeholder="昵称" size="large" style={{ borderRadius: 10, height: 44 }} />
                  </Form.Item>
                  <Button type="primary" htmlType="submit" size="large" block
                    style={{ borderRadius: 12, height: 46, fontWeight: 600, fontSize: 15, background: 'linear-gradient(135deg, #28745a 0%, #3e8469 100%)', border: 'none' }}>
                    注册
                  </Button>
                </Form>
              ),
            },
          ]}
        />
      </div>
    </div>
  )
}
