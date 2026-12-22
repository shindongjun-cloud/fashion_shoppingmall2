import type { ProductDetail } from '../api/product'

// 상품 구조화 데이터 (schema.org Product, JSON-LD): 검색엔진·AI가 이름·가격·재고·옵션·별점을 정확히 읽게 해요 (GEO, 2026-12-22)
// 화면에는 안 보여요. ⚠️ 이 페이지는 브라우저에서 그려져서, 자바스크립트를 실행하는 수집기(구글 등)만 읽을 수 있어요.
// 실행하지 않는 수집기까지 읽히려면 서버에서 미리 그린 화면이 필요해요(12-28 뒤로 미룸)
export default function ProductJsonLd({ product, rating }: { product: ProductDetail; rating: { count: number; average: number } | null }) {
  const origin = window.location.origin
  const url = `${origin}/products/${encodeURIComponent(product.productCode)}`
  const abs = (u: string) => new URL(u, origin).href
  const data = {
    '@context': 'https://schema.org',
    '@type': 'Product',
    name: product.productName,
    sku: product.productCode,
    productID: product.productCode,
    url,
    brand: { '@type': 'Brand', name: 'SLOW ARCHIVE' },
    category: [product.parentCategoryName, product.categoryName].filter(Boolean).join(' > '),
    description: product.description?.split('\n')[0] || undefined,
    image: [...new Set(product.colors.flatMap((c) => c.images.map((i) => abs(i.url))))].slice(0, 10),
    offers: product.colors.flatMap((c) => c.sizes.map((s) => ({
      '@type': 'Offer',
      sku: s.skuCode,
      name: `${c.name} / ${s.sizeName}`,
      color: c.name,
      price: product.price,
      priceCurrency: 'KRW',
      availability: s.soldOut ? 'https://schema.org/OutOfStock' : 'https://schema.org/InStock',
      itemCondition: 'https://schema.org/NewCondition',
      url: `${url}?color=${encodeURIComponent(c.code)}`,
    }))),
    ...(rating && rating.count > 0 ? { aggregateRating: { '@type': 'AggregateRating', ratingValue: Number(rating.average.toFixed(1)), reviewCount: rating.count, bestRating: 5, worstRating: 1 } } : {}),
  }
  // 상품 설명에 </script>가 들어 있어도 태그가 끝나지 않게 < 를 바꿔 써요
  const json = JSON.stringify(data).replace(/</g, '\\u003c')
  return <script type="application/ld+json" dangerouslySetInnerHTML={{ __html: json }} />
}
