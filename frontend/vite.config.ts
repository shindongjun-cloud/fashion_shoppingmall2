import react from '@vitejs/plugin-react'
import { defineConfig, type Plugin } from 'vite'

// 개발 서버(5173)가 /api 요청을 스프링 백엔드(기본 8080)로 넘겨요.
// 그래서 브라우저에서는 같은 주소처럼 보이고, CORS 설정이 필요 없어요.
// 8080을 다른 프로그램(예: 수업용 오라클 컨테이너)이 쓰고 있으면 BACKEND_PORT=8081 처럼 바꿔서 켜요.
const backendPort = process.env.BACKEND_PORT ?? '8080'

// 콘텐츠 보안 정책(CSP, 보안 점검 07 XSS, 2026-12-24)
// 화면이 불러올 수 있는 곳을 정해 둬요. 누가 글에 <script>를 몰래 넣어도 우리 주소·토스가 아니면 브라우저가 실행하지 않아요.
// - 우리 주소('self'): 화면 코드, /api, /images
// - 토스 결제 위젯: 스크립트·결제창(iframe)·통신 (*.tosspayments.com)
// - 구글 폰트: 글꼴 CSS(fonts.googleapis.com)·글꼴 파일(fonts.gstatic.com)
// - style 'unsafe-inline': 토스 위젯이 스타일을 직접 넣어서 필요해요. 스크립트는 inline을 허용하지 않아요
// 빌드한 화면(npm run build → dist)에만 넣어요. 개발 서버는 화면 바로 고침(HMR)이 inline 스크립트를 써서 넣지 않아요.
// 배포할 때 웹 서버(nginx 등)에도 같은 값을 헤더로 붙이고, 헤더에만 되는 frame-ancestors 'none'(다른 사이트가 우리 화면을 틀 안에 넣기 금지)을 더해요.
const CSP = [
  "default-src 'self'",
  "script-src 'self' https://*.tosspayments.com",
  "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com",
  "font-src 'self' https://fonts.gstatic.com",
  "img-src 'self' data: blob: https://*.tosspayments.com",
  "connect-src 'self' https://*.tosspayments.com",
  "frame-src https://*.tosspayments.com",
  "object-src 'none'",
  "base-uri 'self'",
  "form-action 'self'",
].join('; ')

/** 빌드한 index.html 맨 위에 CSP meta 태그를 넣어요 (어느 웹 서버에 올려도 적용) */
function cspMeta(): Plugin {
  return {
    name: 'csp-meta',
    apply: 'build',
    transformIndexHtml: (html) => html.replace('<head>', `<head>\n    <meta http-equiv="Content-Security-Policy" content="${CSP}" />`),
  }
}

const proxy = {
  '/api': `http://localhost:${backendPort}`,
  // 검색엔진·AI 수집기 안내도 백엔드가 DB로 만들어요(SeoController). 배포할 때도 이 두 주소는 백엔드로 넘겨야 해요
  // changeOrigin: false → 백엔드가 원래 주소(localhost:5173)를 받아서 sitemap 링크를 사이트 주소로 써요
  '/robots.txt': { target: `http://localhost:${backendPort}`, changeOrigin: false },
  '/sitemap.xml': { target: `http://localhost:${backendPort}`, changeOrigin: false },
}

export default defineConfig({
  plugins: [react(), cspMeta()],
  server: {
    port: 5173,
    proxy,
    // 발표용 터널(Cloudflare 무료 터널, https://○○.trycloudflare.com)로 들어온 요청을 받아요.
    // 이 줄이 없으면 개발 서버가 모르는 주소라며 403으로 막아요. 다른 주소는 여전히 막혀요 (docs/handoff.md "발표용 터널")
    allowedHosts: ['.trycloudflare.com'],
  },
  // 빌드한 화면 미리 보기(npm run preview, 4173): 배포와 같게 CSP 헤더 + frame-ancestors까지 붙여서 확인해요
  preview: {
    port: 4173,
    proxy,
    headers: { 'Content-Security-Policy': `${CSP}; frame-ancestors 'none'` },
  },
})
