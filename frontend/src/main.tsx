import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { createBrowserRouter, RouterProvider } from 'react-router'
import './index.css'
import Layout from './Layout'
import ProductListPage from './pages/ProductListPage'
import ProductDetailPage from './pages/ProductDetailPage'
import CodeViewerPage from './pages/CodeViewerPage'
import NotFoundPage from './pages/NotFoundPage'

// 주소 → 화면
const router = createBrowserRouter([
  {
    element: <Layout />,
    children: [
      { path: '/', element: <ProductListPage /> },
      { path: '/category/:code', element: <ProductListPage /> },
      { path: '/products/:code', element: <ProductDetailPage /> },
      { path: '/dev/codes', element: <CodeViewerPage /> },   // 개발용: 공통 코드 확인
      { path: '*', element: <NotFoundPage /> },
    ],
  },
])

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <RouterProvider router={router} />
  </StrictMode>,
)
