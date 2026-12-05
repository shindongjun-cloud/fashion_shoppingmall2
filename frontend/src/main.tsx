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
import CartPage from './pages/CartPage'
import CheckoutPage from './pages/CheckoutPage'
import PaymentResultPage from './pages/PaymentResultPage'
import OrdersPage from './pages/OrdersPage'
import OrderDetailPage from './pages/OrderDetailPage'
import AdminLayout from './admin/AdminLayout'
import AdminLoginPage from './admin/AdminLoginPage'
import AdminSetupPage from './admin/AdminSetupPage'
import AdminCustomersPage from './admin/AdminCustomersPage'
import AdminPrivacyLogsPage from './admin/AdminPrivacyLogsPage'
import AdminOrderDashboardPage from './admin/AdminOrderDashboardPage'
import AdminPreparePage from './admin/AdminPreparePage'
import AdminWaitingPage from './admin/AdminWaitingPage'
import AdminShippingPage from './admin/AdminShippingPage'
import AdminPaymentIssuesPage from './admin/AdminPaymentIssuesPage'
import AdminClaimsPage from './admin/AdminClaimsPage'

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
      { path: '/cart', element: <CartPage /> },
      { path: '/checkout', element: <CheckoutPage /> },
      { path: '/payment/success', element: <PaymentResultPage kind="success" /> },   // 토스 성공 주소
      { path: '/payment/fail', element: <PaymentResultPage kind="fail" /> },         // 토스 실패 주소
      { path: '/orders', element: <OrdersPage /> },
      { path: '/orders/:orderNo', element: <OrderDetailPage /> },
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
      { path: 'orders', element: <AdminOrderDashboardPage /> },
      { path: 'orders/prepare', element: <AdminPreparePage /> },
      { path: 'orders/waiting', element: <AdminWaitingPage /> },
      { path: 'orders/shipping', element: <AdminShippingPage /> },
      { path: 'payments', element: <AdminPaymentIssuesPage /> },
      { path: 'claims', element: <AdminClaimsPage /> },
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
