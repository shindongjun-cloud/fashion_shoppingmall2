import { useEffect, useState } from 'react'
import { NavLink } from 'react-router'
import { CS_HOURS, fetchShopInfo, fetchTerms, type ShopInfo, type TermsDoc } from '../api/shop'
import { formatPrice } from '../api/product'

// 사이트 하단 링크로 들어가는 안내 화면: 이용약관 · 개인정보처리방침 · 이용안내 (2026-12-17)

function useShopInfo() {
  const [info, setInfo] = useState<ShopInfo | null>(null)
  useEffect(() => { fetchShopInfo().then(setInfo, () => setInfo(null)) }, [])
  return info
}

function PolicyNav() {
  return (
    <nav className="policy-nav" aria-label="안내 문서">
      <NavLink to="/policy/terms">이용약관</NavLink>
      <NavLink to="/policy/privacy">개인정보처리방침</NavLink>
      <NavLink to="/policy/guide">이용안내</NavLink>
      <NavLink to="/policy/reviews">리뷰 운영 정책</NavLink>
    </nav>
  )
}

/** 이용약관: DB의 지금 버전 이용약관 */
export function TermsPage() {
  const [doc, setDoc] = useState<TermsDoc | null>(null)
  const [err, setErr] = useState(false)
  useEffect(() => {
    document.title = '이용약관 — SLOW ARCHIVE'
    fetchTerms('SERVICE').then(setDoc, () => setErr(true))
  }, [])
  return (
    <section className="policy">
      <p className="policy-eyebrow">TERMS OF USE</p>
      <h1>이용약관</h1>
      <PolicyNav />
      {err && <p className="error">약관을 불러오지 못했어요.</p>}
      {doc && <>
        <p className="policy-meta">버전 {doc.version} · 시행일 {doc.startAt}</p>
        <div className="policy-body">{doc.content}</div>
      </>}
      <p className="policy-demo">포트폴리오용 데모 약관이에요. 실제 운영 전 법률 검토가 필요해요.</p>
    </section>
  )
}

/** 개인정보처리방침: 회원가입 때 동의하는 수집·이용 내용(DB) + 처리 방침 항목 (데모 문서) */
export function PrivacyPage() {
  const info = useShopInfo()
  const [consent, setConsent] = useState<TermsDoc | null>(null)
  useEffect(() => {
    document.title = '개인정보처리방침 — SLOW ARCHIVE'
    fetchTerms('PRIVACY').then(setConsent, () => setConsent(null))
  }, [])
  return (
    <section className="policy">
      <p className="policy-eyebrow">PRIVACY POLICY</p>
      <h1>개인정보처리방침</h1>
      <PolicyNav />
      <div className="policy-body">
        <h2>1. 수집하는 개인정보와 이용 목적</h2>
        <p>{consent ? consent.content : '회원가입·주문·배송·고객 상담에 필요한 최소한의 정보만 수집해요.'}</p>
        <h2>2. 보유 기간</h2>
        <p>회원 탈퇴 시 바로 파기해요. 다만 관계 법령에 따라 계약·청약철회·대금결제 기록은 5년, 소비자 불만·분쟁 처리 기록은 3년 동안 보관해요.</p>
        <h2>3. 제3자 제공</h2>
        <p>상품 배송을 위해 택배사에 받는 분 이름·연락처·주소를, 결제를 위해 결제대행사(토스페이먼츠)에 주문 정보를 제공해요.</p>
        <h2>4. 파기 방법</h2>
        <p>전자 파일은 복구할 수 없는 방법으로 지우고, 종이 문서는 분쇄해요. 비밀번호·연락처 등 중요한 정보는 암호화해서 저장해요.</p>
        <h2>5. 이용자의 권리</h2>
        <p>언제든지 내 정보에서 개인정보를 확인·수정하거나 회원 탈퇴를 할 수 있어요. 마케팅 수신 동의도 내 정보에서 바꿀 수 있어요.</p>
        <h2>6. 개인정보 보호책임자</h2>
        <p>{info ? `${info.privacyOfficerName} · ${info.privacyOfficerContact}` : '-'}</p>
      </div>
      <p className="policy-demo">포트폴리오용 데모 문서예요. 실제 운영 전 개인정보보호법에 맞춰 법률 검토가 필요해요.</p>
    </section>
  )
}

/** 이용안내: 주문·결제·배송·교환·반품 (배송비는 지금 배송비 정책에서) */
export function GuidePage() {
  const info = useShopInfo()
  useEffect(() => { document.title = '이용안내 — SLOW ARCHIVE' }, [])
  const won = (n: number | undefined) => (n === undefined ? '-' : formatPrice(n))
  return (
    <section className="policy">
      <p className="policy-eyebrow">SHOPPING GUIDE</p>
      <h1>이용안내</h1>
      <PolicyNav />
      <div className="policy-body">
        <h2>주문 · 결제</h2>
        <p>회원·비회원 모두 주문할 수 있어요. 결제는 신용카드·간편결제(토스페이먼츠)로 해요. 결제 대기 주문은 30분이 지나면 자동으로 취소돼요.</p>
        <h2>배송</h2>
        <table className="policy-table"><tbody>
          <tr><th>기본 배송비</th><td>{won(info?.baseShippingFee)} ({won(info?.freeShippingThreshold)} 이상 무료)</td></tr>
          <tr><th>제주 · 도서산간</th><td>제주 +{won(info?.jejuSurcharge)} · 도서산간 +{won(info?.remoteSurcharge)}</td></tr>
          <tr><th>배송 기간</th><td>결제 후 영업일 기준 1~3일 (주말·공휴일 제외)</td></tr>
        </tbody></table>
        <h2>교환 · 반품</h2>
        <table className="policy-table"><tbody>
          <tr><th>신청 기간</th><td>단순 변심은 받은 날부터 7일 안 · 불량·오배송은 안 날부터 30일(받은 날부터 3개월) 안. 주문 내역에서 신청</td></tr>
          <tr><th>반품 배송비</th><td>단순 변심 편도 {won(info?.returnOneWayFee)} · 상품 불량·오배송은 무료</td></tr>
          <tr><th>교환 배송비</th><td>왕복 {won(info?.exchangeRoundTripFee)} · 사이즈 교환 1회 무료</td></tr>
          <tr><th>교환·반품 주소</th><td>{info ? info.complaintAddress ?? info.businessAddress : '-'}</td></tr>
        </tbody></table>
        <p>착용·세탁했거나 택을 뗀 상품, 받은 날부터 7일이 지난 상품은 교환·반품이 어려워요.</p>
        <h2>적립금 · 쿠폰</h2>
        <p>구매 확정 시 결제 금액의 1%, 리뷰를 쓰면 100P(사진 리뷰 500P)가 적립돼요. 쿠폰은 주문서에서 골라 써요.</p>
        <h2>고객센터</h2>
        <p>{info?.mainPhone ?? '-'} · {CS_HOURS.weekday} ({CS_HOURS.lunch}) · {CS_HOURS.off} · {info?.mainEmail ?? ''}</p>
      </div>
      <p className="policy-demo">포트폴리오용 데모 안내예요. 실제 운영 전 검증이 필요해요.</p>
    </section>
  )
}

/**
 * 리뷰 운영 정책 (RV-20): 작성 권한·게시 기간·숨김 기준·이의 제기. 화면 문구는 실제 동작(ReviewService·AdminReviewService)과 같게 써요.
 * 관리자는 여기 적은 기준으로만 숨겨요(불리한 리뷰를 골라 지우지 않음). 법률 문구는 검증 필요
 */
export function ReviewPolicyPage() {
  const info = useShopInfo()
  useEffect(() => { document.title = '리뷰 운영 정책 — SLOW ARCHIVE' }, [])
  return (
    <section className="policy">
      <p className="policy-eyebrow">REVIEW POLICY</p>
      <h1>리뷰 운영 정책</h1>
      <PolicyNav />
      <div className="policy-body">
        <h2>누가 쓸 수 있나요</h2>
        <ul>
          <li>회원으로 주문하고 <b>배송 완료 · 구매 확정 · 교환 완료</b>된 상품만 써요. 비회원 주문은 리뷰를 쓸 수 없어요.</li>
          <li>한 주문의 같은 상품에는 리뷰를 <b>하나</b>만 써요. 교환·반품이 진행 중이면 끝난 뒤에 써요.</li>
          <li>별점(1~5)과 10자 이상의 글, 사진은 5장까지 올릴 수 있어요. 쓴 뒤에도 고칠 수 있고, 고친 리뷰에는 "수정됨"이 표시돼요.</li>
          <li>AI 에이전트(쇼핑 도우미)는 리뷰를 쓸 수 없어요. 실제로 산 회원만 써요.</li>
        </ul>
        <h2>언제 게시되고, 얼마나 보이나요</h2>
        <ul>
          <li>쓰면 <b>바로 게시</b>돼요. 미리 검사해서 골라 올리지 않아요.</li>
          <li>작성자가 지우거나 탈퇴하기 전까지, 아래 숨김 기준에 해당하지 않으면 <b>기간 제한 없이</b> 보여요.</li>
          <li>상품 화면의 기본 순서는 <b>최신순</b>이고, 별점 높은순·낮은순·사진 리뷰만 보기를 고를 수 있어요. 평균 별점과 리뷰 수는 게시된 리뷰 <b>전부</b>로 계산해요.</li>
        </ul>
        <h2>적립금 (경제적 대가 표시)</h2>
        <p>리뷰를 쓰면 글 리뷰 100P, 사진 리뷰 500P를 드려요(구매 확정과 게시가 모두 된 뒤 확정). 별점이나 내용과 관계없이 같은 금액이에요.
          따라서 이 쇼핑몰의 리뷰는 <b>적립금을 받고 쓴 리뷰</b>예요. 숨김 기준에 해당해 숨겨지면 적립금이 취소되거나 회수될 수 있어요(개인정보 노출로 숨긴 경우는 유지).</p>
        <h2>숨기는 기준 (이 기준으로만 숨겨요)</h2>
        <table className="policy-table"><tbody>
          <tr><th>욕설 · 비방</th><td>욕설, 특정인을 비하하거나 모욕하는 내용</td></tr>
          <tr><th>광고 · 홍보</th><td>다른 상품·사이트 홍보, 링크, 상품과 관계없는 내용</td></tr>
          <tr><th>개인정보 노출</th><td>이름·전화번호·주소·주문번호 등이 글이나 사진에 보이는 경우 (작성자 보호를 위해 숨겨요)</td></tr>
          <tr><th>반품 완료</th><td>리뷰를 쓴 상품을 모두 반품한 경우 자동으로 숨겨요</td></tr>
        </tbody></table>
        <p><b>별점이 낮거나 불만을 적었다는 이유만으로는 숨기거나 지우지 않아요.</b> 판매자는 리뷰에 답변을 달 수 있지만 리뷰 내용을 고치지 않아요.
          숨김은 처리한 관리자와 사유가 기록으로 남아요.</p>
        <h2>이의 제기</h2>
        <p>내 리뷰가 숨겨졌는데 기준에 맞지 않는다고 생각되면 고객센터로 알려 주세요. 담당자가 그 주문의 기록에 남기고 다시 확인해서,
          기준에 해당하지 않으면 숨김을 풀어요. (숨김을 풀어도 이미 회수된 적립금은 다시 드리지 않아요.)</p>
        <p>{info?.mainPhone ?? '-'} · {CS_HOURS.weekday} ({CS_HOURS.lunch}) · {CS_HOURS.off} · {info?.mainEmail ?? ''}</p>
      </div>
      <p className="policy-demo">포트폴리오용 데모 안내예요. 리뷰 공개·경제적 대가 표시 문구는 실제 운영 전 법률 검토가 필요해요(검증 필요).</p>
    </section>
  )
}
