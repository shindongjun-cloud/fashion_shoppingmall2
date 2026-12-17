import { Link } from 'react-router'
import { formatPrice, type ProductCard } from '../api/product'

// 상품 카드: 마우스를 올리면 두 번째 사진으로 바뀌어요
export default function ProductTile({ p }: { p: ProductCard }) {
  return (
    <li className={`tile${p.soldOut ? ' sold-out' : ''}`}>
      <Link to={`/products/${p.productCode}`}>
        <div className="tile-img">
          {p.imageUrl && <img src={p.imageUrl} alt={p.imageAlt ?? p.productName} loading="lazy" />}
          {p.hoverImageUrl && <img className="tile-hover" src={p.hoverImageUrl} alt="" loading="lazy" />}
          {p.soldOut && <span className="tile-badge">SOLD OUT</span>}
        </div>
        <p className="tile-cat">{p.categoryName}</p>
        <p className="tile-name">{p.productName}</p>
        {p.promotion && p.listPrice > p.price ? (
          <p className="tile-price">
            <span className="sale-rate">{p.promotion.rate}%</span> {formatPrice(p.price)} <s className="list-price">{formatPrice(p.listPrice)}</s>
          </p>
        ) : <p className="tile-price">{formatPrice(p.price)}</p>}
        <div className="tile-swatches">
          {p.colors.map((c) => <span key={c.code} title={c.name} style={{ background: c.hex }} />)}
        </div>
      </Link>
    </li>
  )
}
