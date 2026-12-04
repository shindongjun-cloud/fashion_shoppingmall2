import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// 개발 서버(5173)가 /api 요청을 스프링 백엔드(기본 8080)로 넘겨요.
// 그래서 브라우저에서는 같은 주소처럼 보이고, CORS 설정이 필요 없어요.
// 8080을 다른 프로그램(예: 수업용 오라클 컨테이너)이 쓰고 있으면 BACKEND_PORT=8081 처럼 바꿔서 켜요.
const backendPort = process.env.BACKEND_PORT ?? '8080'

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': `http://localhost:${backendPort}`,
    },
  },
})
