import { BrowserRouter, Routes, Route, Navigate, useLocation } from 'react-router-dom'
import { ConfigProvider, theme, Layout, Button, Space } from 'antd'
import {
  HomeOutlined, HistoryOutlined, OrderedListOutlined,
  CrownOutlined, LoginOutlined, LogoutOutlined,
} from '@ant-design/icons'
import { useNavigate } from 'react-router-dom'
import { useAuthStore } from './stores/auth'
import LoginPage from './pages/Login'
import RoomsPage from './pages/Rooms'
import RoomDetailPage from './pages/RoomDetail'
import MyBidsPage from './pages/Bids'
import MyOrdersPage from './pages/Orders'
import './App.css'

const { Header, Content } = Layout

function AppHeader() {
  const { nickname, isLoggedIn, logout } = useAuthStore()
  const navigate = useNavigate()
  const location = useLocation()
  const currentPath = location.pathname

  return (
    <Header className="customer-header">
      <Space size={18} className="customer-header__left">
        <span
          onClick={() => navigate('/')}
          className="customer-brand">
          <span className="customer-brand__mark"><CrownOutlined /></span>
          <span>雅拍</span>
        </span>
        <nav className="customer-nav">
          <Button type="text" className={currentPath === '/' ? 'is-active' : ''}
            icon={<HomeOutlined />} onClick={() => navigate('/')}>首页</Button>
          {isLoggedIn() && <>
            <Button type="text" className={currentPath === '/bids' ? 'is-active' : ''}
              icon={<HistoryOutlined />} onClick={() => navigate('/bids')}>出价</Button>
            <Button type="text" className={currentPath === '/orders' ? 'is-active' : ''}
              icon={<OrderedListOutlined />} onClick={() => navigate('/orders')}>订单</Button>
          </>}
        </nav>
      </Space>
      <Space>
        {isLoggedIn() ? (
          <Space size={12}>
            <span className="customer-nickname">{nickname}</span>
            <Button size="small" className="customer-logout"
              icon={<LogoutOutlined />} onClick={() => { logout(); navigate('/') }}>退出</Button>
          </Space>
        ) : (
          <Button type="primary" shape="round" icon={<LoginOutlined />}
            className="customer-login-button"
            onClick={() => navigate('/login')}>登录</Button>
        )}
      </Space>
    </Header>
  )
}

export default function App() {
  return (
    <ConfigProvider
      theme={{
        algorithm: theme.defaultAlgorithm,
        token: {
          colorPrimary: '#28745a',
          colorInfo: '#28745a',
          colorSuccess: '#3f7f66',
          colorWarning: '#b68843',
          colorError: '#b84c48',
          colorText: '#17293b',
          colorTextSecondary: '#697582',
          colorBgBase: '#fbf8f1',
          colorBgContainer: '#fffdf9',
          colorBgLayout: '#f3f0e8',
          colorBorder: '#ded7cc',
          colorBorderSecondary: '#e8e1d6',
          borderRadius: 12,
          fontFamily: '-apple-system, BlinkMacSystemFont, "PingFang SC", "Helvetica Neue", sans-serif',
        },
      }}
    >
      <BrowserRouter>
        <Layout className="customer-shell">
          <AppHeader />
          <Content>
            <Routes>
              <Route path="/" element={<RoomsPage />} />
              <Route path="/login" element={<LoginPage />} />
              <Route path="/room/:roomId" element={<RoomDetailPage />} />
              <Route path="/bids" element={<MyBidsPage />} />
              <Route path="/orders" element={<MyOrdersPage />} />
              <Route path="*" element={<Navigate to="/" replace />} />
            </Routes>
          </Content>
        </Layout>
      </BrowserRouter>
    </ConfigProvider>
  )
}
