import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// 개발 서버(5173)가 /api 요청을 스프링 백엔드(8080)로 넘겨요.
// 그래서 브라우저에서는 같은 주소처럼 보이고, CORS 설정이 필요 없어요.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
})
