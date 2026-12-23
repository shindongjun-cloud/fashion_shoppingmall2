import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { createBrowserRouter, RouterProvider } from 'react-router'
import './index.css'
import Layout from './Layout'
import FindAccountPage from './pages/FindAccountPage'
import AgentConnectPage from './pages/AgentConnectPage'
import AgentDemoPage from './pages/AgentDemoPage'
import AdminAgentsPage from './admin/AdminAgentsPage'
import HomePage from './pages/HomePage'
import ProductListPage from './pages/ProductListPage'
import ProductDetailPage from './pages/ProductDetailPage'
import CodeViewerPage from './pages/CodeViewerPage'
import NotFoundPage from './pages/NotFoundPage'
import SignupPage from './pages/SignupPage'
import LoginPage from './pages/LoginPage'
import MyDashboard from './pages/my/MyDashboard'
import MyShell from './pages/my/MyShell'
import MyProfilePage from './pages/my/MyProfilePage'
import { MyAddressPage, MyAgentsPage, MyCouponsPage, MyPointsPage } from './pages/my/MyBenefitPages'
import CartPage from './pages/CartPage'
import CheckoutPage from './pages/CheckoutPage'
import GuestCheckoutPage from './pages/GuestCheckoutPage'
import GuestLookupPage from './pages/GuestLookupPage'
import PaymentResultPage from './pages/PaymentResultPage'
import OrdersPage from './pages/OrdersPage'
import OrderDetailPage from './pages/OrderDetailPage'
import AdminLayout from './admin/AdminLayout'
import AdminLoginPage from './admin/AdminLoginPage'
import AdminSetupPage from './admin/AdminSetupPage'
import AdminCustomersPage from './admin/AdminCustomersPage'
import AdminPrivacyLogsPage from './admin/AdminPrivacyLogsPage'
import AdminStaffPage from './admin/AdminStaffPage'
import AdminOrderDashboardPage from './admin/AdminOrderDashboardPage'
import AdminPreparePage from './admin/AdminPreparePage'
import AdminWaitingPage from './admin/AdminWaitingPage'
import AdminShippingPage from './admin/AdminShippingPage'
import AdminPaymentIssuesPage from './admin/AdminPaymentIssuesPage'
import AdminClaimsPage from './admin/AdminClaimsPage'
import AdminReturnsPage from './admin/AdminReturnsPage'
import AdminAllOrdersPage from './admin/AdminAllOrdersPage'
import AdminProductsPage from './admin/AdminProductsPage'
import AdminProductEditPage from './admin/AdminProductEditPage'
import AdminCategoriesPage from './admin/AdminCategoriesPage'
import AdminInventoryPage from './admin/AdminInventoryPage'
import AdminPurchaseOrdersPage from './admin/AdminPurchaseOrdersPage'
import AdminPurchaseOrderNewPage from './admin/AdminPurchaseOrderNewPage'
import AdminPartnersPage from './admin/AdminPartnersPage'
import AdminCouponsPage from './admin/AdminCouponsPage'
import AdminPromotionsPage from './admin/AdminPromotionsPage'
import AdminPointsPage from './admin/AdminPointsPage'
import AdminCustomerOverviewPage from './admin/AdminCustomerOverviewPage'
import AdminOrderMembersPage from './admin/AdminOrderMembersPage'
import AdminMemberLoginsPage from './admin/AdminMemberLoginsPage'
import AdminRefundsPage from './admin/AdminRefundsPage'
import AdminReviewsPage from './admin/AdminReviewsPage'
import AdminStatsPage from './admin/AdminStatsPage'
import AdminWithdrawalsPage from './admin/AdminWithdrawalsPage'
import MyReviewsPage from './pages/MyReviewsPage'
import { GuidePage, PrivacyPage, ReviewPolicyPage, TermsPage } from './pages/PolicyPages'

// 주소 → 화면
const router = createBrowserRouter([
  {
    element: <Layout />,
    children: [
      { path: '/', element: <HomePage /> },
      { path: '/shop', element: <ProductListPage /> },   // 전체 상품(신상품 순)·검색
      { path: '/category/:code', element: <ProductListPage /> },
      { path: '/products/:code', element: <ProductDetailPage /> },
      { path: '/signup', element: <SignupPage /> },
      { path: '/login', element: <LoginPage /> },
      { path: '/my', element: <MyDashboard /> },
      { path: '/my/profile', element: <MyProfilePage /> },
      { path: '/my/points', element: <MyPointsPage /> },
      { path: '/my/coupons', element: <MyCouponsPage /> },
      { path: '/my/address', element: <MyAddressPage /> },
      { path: '/my/agents', element: <MyAgentsPage /> },
      { path: '/policy/terms', element: <TermsPage /> },
      { path: '/policy/privacy', element: <PrivacyPage /> },
      { path: '/policy/guide', element: <GuidePage /> },
      { path: '/policy/reviews', element: <ReviewPolicyPage /> },
      { path: '/my/reviews', element: <MyShell en="REVIEW" title="내 리뷰"><MyReviewsPage /></MyShell> },
      { path: '/cart', element: <CartPage /> },
      { path: '/checkout', element: <CheckoutPage /> },
      { path: '/guest/checkout', element: <GuestCheckoutPage /> },   // 비회원 주문서
      { path: '/guest/lookup', element: <GuestLookupPage /> },       // 비회원 주문 조회
      { path: '/payment/success', element: <PaymentResultPage kind="success" /> },   // 토스 성공 주소
      { path: '/payment/fail', element: <PaymentResultPage kind="fail" /> },         // 토스 실패 주소
      { path: '/orders', element: <MyShell en="ORDER" title="주문 내역 조회"><OrdersPage /></MyShell> },
      { path: '/orders/:orderNo', element: <OrderDetailPage /> },
      { path: '/find-id', element: <FindAccountPage key="id" mode="id" /> },
      { path: '/password-reset', element: <FindAccountPage key="pw" mode="password" /> },
      { path: '/agent/connect', element: <AgentConnectPage /> },   // AI 에이전트 연결 동의
      { path: '/agent/demo', element: <AgentDemoPage /> },         // AI 에이전트 체험 (데모 전용)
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
      { path: 'orders/all', element: <AdminAllOrdersPage /> },
      { path: 'orders/prepare', element: <AdminPreparePage /> },
      { path: 'orders/waiting', element: <AdminWaitingPage /> },
      { path: 'orders/shipping', element: <AdminShippingPage /> },
      { path: 'payments', element: <AdminPaymentIssuesPage /> },
      { path: 'claims', element: <AdminClaimsPage /> },
      { path: 'refunds', element: <AdminRefundsPage /> },
      { path: 'returns', element: <AdminReturnsPage key="RETURN" action="RETURN" /> },
      { path: 'exchanges', element: <AdminReturnsPage key="EXCHANGE" action="EXCHANGE" /> },
      { path: 'products', element: <AdminProductsPage /> },
      { path: 'products/:code', element: <AdminProductEditPage /> },
      { path: 'categories', element: <AdminCategoriesPage /> },
      { path: 'inventory', element: <AdminInventoryPage /> },
      { path: 'purchase-orders', element: <AdminPurchaseOrdersPage /> },
      { path: 'purchase-orders/new', element: <AdminPurchaseOrderNewPage /> },
      { path: 'partners', element: <AdminPartnersPage /> },
      { path: 'coupons', element: <AdminCouponsPage /> },
      { path: 'promotions', element: <AdminPromotionsPage /> },
      { path: 'points', element: <AdminPointsPage /> },
      { path: 'reviews', element: <AdminReviewsPage /> },
      { path: 'stats', element: <AdminStatsPage /> },
      { path: 'withdrawals', element: <AdminWithdrawalsPage /> },
      { path: 'customers', element: <AdminCustomersPage /> },
      { path: 'customers/overview', element: <AdminCustomerOverviewPage /> },
      { path: 'customers/order-members', element: <AdminOrderMembersPage /> },
      { path: 'customers/logins', element: <AdminMemberLoginsPage /> },
      { path: 'privacy-logs', element: <AdminPrivacyLogsPage /> },
      { path: 'staff', element: <AdminStaffPage /> },
      { path: 'agents', element: <AdminAgentsPage /> },
    ],
  },
])

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <RouterProvider router={router} />
  </StrictMode>,
)
