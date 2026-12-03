import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { createBrowserRouter, RouterProvider } from 'react-router'
import './index.css'
import Layout from './Layout'
import ProductListPage from './pages/ProductListPage'
import ProductDetailPage from './pages/ProductDetailPage'
import CodeViewerPage from './pages/CodeViewerPage'
import NotFoundPage from './pages/NotFoundPage'
import SignupPage from './pages/SignupPage'
import LoginPage from './pages/LoginPage'
import MyPage from './pages/MyPage'
import AdminLayout from './admin/AdminLayout'
import AdminLoginPage from './admin/AdminLoginPage'
import AdminSetupPage from './admin/AdminSetupPage'
import AdminCustomersPage from './admin/AdminCustomersPage'
import AdminPrivacyLogsPage from './admin/AdminPrivacyLogsPage'

// 주소 → 화면
const router = createBrowserRouter([
  {
    element: <Layout />,
    children: [
      { path: '/', element: <ProductListPage /> },
      { path: '/category/:code', element: <ProductListPage /> },
      { path: '/products/:code', element: <ProductDetailPage /> },
      { path: '/signup', element: <SignupPage /> },
      { path: '/login', element: <LoginPage /> },
      { path: '/my', element: <MyPage /> },
      { path: '/dev/codes', element: <CodeViewerPage /> },   // 개발용: 공통 코드 확인
      { path: '*', element: <NotFoundPage /> },
    ],
  },
  // 관리자 화면: 쇼핑몰 메뉴 없이 따로
  {
    path: '/admin',
    element: <AdminLayout />,
    children: [
      { index: true, element: null },
      { path: 'login', element: <AdminLoginPage /> },
      { path: 'setup', element: <AdminSetupPage /> },
      { path: 'customers', element: <AdminCustomersPage /> },
      { path: 'privacy-logs', element: <AdminPrivacyLogsPage /> },
    ],
  },
])

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <RouterProvider router={router} />
  </StrictMode>,
)
