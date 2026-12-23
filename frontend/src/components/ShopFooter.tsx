import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import type { CategoryNode } from '../api/product'
import { CS_HOURS, fetchShopInfo, type ShopInfo } from '../api/shop'

// 사이트 하단 (2026-12-17): 고객센터 · 사업자 정보(전자상거래법 표시 항목, 검증 필요) · 교환/반품 주소 · 쇼핑 메뉴
// 맨 아래 줄: 홈 · 이용약관 · 개인정보처리방침(굵게) · 이용안내
export default function ShopFooter({ categories }: { categories: CategoryNode[] }) {
  const [info, setInfo] = useState<ShopInfo | null>(null)
  useEffect(() => { fetchShopInfo().then(setInfo, () => setInfo(null)) }, [])
  return (
    <>
      <div className="sa-footer-inner">
        <div className="sa-footer-col">
          <p className="sa-footer-head">C/S CENTER</p>
          <p className="sa-footer-phone">{info?.mainPhone ?? ''}</p>
          <p>{CS_HOURS.weekday}<br />{CS_HOURS.lunch}<br />{CS_HOURS.off}</p>
          <p className="sa-footer-small">메일 문의 {info?.mainEmail ?? ''}</p>
          <div className="sa-footer-buttons">
            <Link to="/guest/lookup">비회원 주문조회</Link>
            <Link to="/orders">주문내역</Link>
          </div>
        </div>
        <div className="sa-footer-col sa-footer-company">
          <p className="sa-footer-logo">SLOW ARCHIVE</p>
          <p className="sa-footer-tag">CLOTHING FOR EVERYDAY LIFE</p>
          {info && <dl className="sa-footer-biz">
            <div><dt>COMPANY.</dt><dd>{info.companyName}</dd></div>
            <div><dt>OWNER.</dt><dd>{info.representativeName}</dd></div>
            <div><dt>TEL.</dt><dd>{info.mainPhone}</dd></div>
            <div><dt>ADDRESS.</dt><dd>{info.businessAddress}</dd></div>
            <div><dt>BUSINESS LICENSE.</dt><dd>{info.businessNo}</dd></div>
            <div><dt>ONLINE ORDER LICENSE.</dt><dd>{info.mailOrderReportNo}</dd></div>
            <div><dt>CHIEF PRIVACY OFFICER.</dt><dd>{info.privacyOfficerName}</dd></div>
            <div><dt>E-MAIL.</dt><dd>{info.mainEmail}</dd></div>
            <div><dt>HOSTING BY</dt><dd>{info.hostingProviderName}</dd></div>
          </dl>}
          <p className="sa-footer-copy">COPYRIGHT © SLOW ARCHIVE. ALL RIGHTS RESERVED.</p>
        </div>
        <div className="sa-footer-col">
          <p className="sa-footer-head">RETURN / EXCHANGE</p>
          <p><b>{info ? info.complaintAddress ?? info.businessAddress : ''}</b></p>
          <p className="sa-footer-small">교환·반품은 주문내역에서 먼저 신청한 뒤 보내 주세요. 지정 택배사가 방문해요.</p>
          <div className="sa-footer-buttons"><Link to="/policy/guide">교환·반품 안내</Link></div>
          <p className="sa-footer-head sa-footer-head-gap">SHOP</p>
          <div className="sa-footer-shop">
            {categories.map((t) => <Link key={t.code} to={`/category/${t.code}`}>{t.name}</Link>)}
          </div>
        </div>
      </div>
      <nav className="sa-footer-bar" aria-label="약관·안내">
        <Link to="/">홈으로</Link>
        <Link to="/policy/terms">이용약관</Link>
        <Link to="/policy/privacy" className="strong">개인정보처리방침</Link>
        <Link to="/policy/guide">이용안내</Link>
        <Link to="/policy/reviews">리뷰 운영 정책</Link>
      </nav>
    </>
  )
}
