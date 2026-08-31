import { Outlet, useNavigate, useLocation } from 'react-router-dom'
import { Avatar, Layout, Menu, Button, Space, Typography } from 'antd'
import { ShopOutlined, OrderedListOutlined, PlayCircleOutlined, LogoutOutlined, CrownOutlined, UserOutlined } from '@ant-design/icons'
import { useAuthStore } from '../stores/auth'
import './AppLayout.css'

const { Header, Sider, Content } = Layout

const menuItems = [
  { key: '/admin/room', icon: <PlayCircleOutlined />, label: '直播间' },
  { key: '/admin/auctions', icon: <ShopOutlined />, label: '竞拍管理' },
  { key: '/admin/orders', icon: <OrderedListOutlined />, label: '订单管理' },
]

export default function AppLayout() {
  const navigate = useNavigate()
  const location = useLocation()
  const { nickname, logout } = useAuthStore()
  const selectedKey = menuItems.find((item) => location.pathname.startsWith(item.key))?.key
    || '/admin/auctions'
  const pageTitle = menuItems.find((item) => item.key === selectedKey)?.label || '商家中心'

  return (
    <Layout className="merchant-shell">
      <Sider theme="dark" className="merchant-sider" width={224}>
        <div className="merchant-brand">
          <span className="merchant-brand__mark"><CrownOutlined /></span>
          <div>
            <strong>雅拍</strong>
            <small>商家管理中心</small>
          </div>
        </div>
        <Menu
          theme="dark"
          selectedKeys={[selectedKey]}
          items={menuItems}
          onClick={({ key }) => navigate(key)}
          className="merchant-menu"
        />
        <div className="merchant-sider__foot">LIVE AUCTION STUDIO</div>
      </Sider>
      <Layout>
        <Header className="merchant-header">
          <div>
            <Typography.Text className="merchant-header__eyebrow">MERCHANT CONSOLE</Typography.Text>
            <Typography.Title level={4}>{pageTitle}</Typography.Title>
          </div>
          <Space size={14}>
            <Avatar className="merchant-avatar" icon={<UserOutlined />} />
            <div className="merchant-user">
              <strong>{nickname || '商家用户'}</strong>
              <small>已登录</small>
            </div>
            <Button size="small" icon={<LogoutOutlined />} className="merchant-logout"
              onClick={() => { logout(); navigate('/login') }}>退出</Button>
          </Space>
        </Header>
        <Content className="merchant-content">
          <div className="merchant-content__surface">
            <Outlet />
          </div>
        </Content>
      </Layout>
    </Layout>
  )
}
