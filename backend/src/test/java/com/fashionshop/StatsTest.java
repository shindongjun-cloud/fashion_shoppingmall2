package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.admin.AdminMemberService;
import com.fashionshop.stats.AdminStatsService;

/** 통계: 오늘 결제한 주문이 오늘 매출·판매 순위·구매 상위 회원에 잡히는지, 권한, 기간 검사 */
class StatsTest extends AdminOrderTestBase {

    @Autowired AdminStatsService stats;
    @Autowired AdminMemberService members;

    @Test
    void 오늘_결제가_매출과_순위에_잡혀요() throws Exception {
        LocalDate today = jdbc.queryForObject("SELECT CURDATE()", LocalDate.class);
        var before = stats.today(superA);
        String no = order(2, true);
        long paid = jdbc.queryForObject("SELECT final_payment_amount FROM orders WHERE order_no = ?", Long.class, no);
        String code = jdbc.queryForObject("SELECT MAX(product_code) FROM order_item WHERE order_id = ?", String.class, orderIdOf(no));

        var after = stats.today(superA);
        assertThat(after.paid() - before.paid()).isEqualTo(paid);
        assertThat(after.paidCount() - before.paidCount()).isEqualTo(1);
        assertThat(after.last7()).hasSize(8);

        var day = stats.sales(superA, "DAY", today, today);
        assertThat(day).hasSize(1);
        assertThat(day.get(0).net()).isEqualTo(day.get(0).paid() - day.get(0).refunded());
        assertThat(stats.sales(superA, "MONTH", today.minusDays(40), today)).isNotEmpty();
        assertThat(stats.sales(superA, "METHOD", today, today)).isNotEmpty();

        assertThat(stats.productRank(superA, today, today, null, code, 10)).singleElement()
                .satisfies(r -> assertThat(r.quantity()).isGreaterThanOrEqualTo(2));
        assertThat(stats.topBuyers(superA, today, today, 200)).anyMatch(b -> b.memberId() == lastMember.id() && b.paid() >= paid);

        assertThatThrownBy(() -> stats.today(wh)).hasMessageContaining("통계는");
        assertThatThrownBy(() -> stats.sales(superA, "DAY", today, today.minusDays(1))).hasMessageContaining("시작일");
        assertThat(stats.withdrawals(cs, "ALL", "", today.minusDays(365), today)).isNotNull();
        assertThatThrownBy(() -> stats.withdrawals(wh, "ALL", "", null, null)).hasMessageContaining("탈퇴 회원은");
    }

    /** 메인 대시보드: 오늘 결제가 오늘 KPI·이 시간 칸·결제 수단·분류에 잡히고, 세 기간 모두 칸 수가 맞아요 */
    @Test
    void 메인_대시보드가_기간별로_맞게_나와요() throws Exception {
        var before = stats.overview(superA, "DAY");
        String no = order(2, true);
        long paid = jdbc.queryForObject("SELECT final_payment_amount FROM orders WHERE order_no = ?", Long.class, no);
        int hour = jdbc.queryForObject("SELECT HOUR(paid_at) FROM orders WHERE order_no = ?", Integer.class, no);

        var after = stats.overview(superA, "DAY");
        assertThat(after.cur().paid() - before.cur().paid()).isEqualTo(paid);
        assertThat(after.cur().orders() - before.cur().orders()).isEqualTo(1);
        assertThat(after.cur().net()).isEqualTo(after.cur().paid() - after.cur().refunded());
        assertThat(after.series()).hasSize(24);
        assertThat(after.series().get(hour).cur() - before.series().get(hour).cur()).isEqualTo(paid);
        assertThat(after.series().stream().filter(x -> x.cur() != null).count()).isEqualTo(after.now().getHour() + 1);
        assertThat(after.series().stream().mapToLong(x -> x.cur() == null ? 0 : x.cur()).sum()).isEqualTo(after.cur().paid());
        assertThat(after.methods().stream().mapToLong(AdminStatsService.Share::amount).sum()).isGreaterThanOrEqualTo(paid);
        assertThat(after.categories()).isNotEmpty();
        assertThat(after.prevTo()).isEqualTo(after.now().minusDays(1));

        var month = stats.overview(superA, "MONTH");
        assertThat(month.series()).hasSizeBetween(28, 31);
        int prevDays = month.prevFrom().toLocalDate().lengthOfMonth();
        assertThat(month.series().stream().filter(x -> x.prev() != null).count()).isEqualTo(prevDays);   // 지난달에 없는 날은 비워요
        var year = stats.overview(superA, "YEAR");
        assertThat(year.series()).hasSize(12);
        assertThat(year.cur().paid()).isGreaterThanOrEqualTo(after.cur().paid());

        assertThatThrownBy(() -> stats.overview(superA, "WEEK")).hasMessageContaining("기간은");
        assertThatThrownBy(() -> stats.overview(wh, "DAY")).hasMessageContaining("통계는");
    }

    /** 카페24 참고 화면: 분류별 순위 · 취소/반품 순위 · 고객 현황 · 주문 회원 · 접속 기록 · 적립금 검색 · 회원 조회 필터 */
    @Test
    void 고객_적립금_상품분석_화면이_실제_주문을_보여줘요() throws Exception {
        LocalDate today = jdbc.queryForObject("SELECT CURDATE()", LocalDate.class);
        String no = order(2, true);
        long memberId = lastMember.id();
        String code = jdbc.queryForObject("SELECT MAX(product_code) FROM order_item WHERE order_id = ?", String.class, orderIdOf(no));

        // 분류별 판매 순위: 이 상품의 분류가 2개 이상
        long categoryId = jdbc.queryForObject("SELECT category_id FROM product WHERE product_code = ?", Long.class, code);
        assertThat(stats.categoryRank(superA, today, today, 100)).anyMatch(r -> r.categoryId() == categoryId && r.quantity() >= 2);

        // 고객 현황 · 주문 회원 · 접속 기록 (고객센터 역할)
        var ov = members.overview(cs);
        assertThat(ov.todayJoined()).isGreaterThanOrEqualTo(1);
        assertThat(ov.todayVisited()).isGreaterThanOrEqualTo(1);
        assertThat(ov.total()).isGreaterThanOrEqualTo(ov.active());
        var om = members.orderMembers(cs, today, today, null, null, null, null, "PAID_DESC", 1);
        assertThat(om.items()).anyMatch(r -> r.memberId() == memberId && r.orders() >= 1 && r.lastOrderNo().equals(no) && "CARD".equals(r.methods()));
        assertThat(members.logins(cs, memberId, null, today, today, 1).items()).isNotEmpty()
                .allMatch(r -> r.memberId() == memberId && "OWN".equals(r.loginType()));
        assertThatThrownBy(() -> members.overview(wh)).isInstanceOf(RuntimeException.class);

        // 적립금: 구매 적립은 구매 확정 전이라 미가용(적립 예정) 탭에 보여요
        TestBrowser admin = loggedInAdmin("CS");
        var pend = admin.get("/api/admin/points/search?memberId=" + memberId + "&tab=PENDING&from=" + today + "&to=" + today);
        assertThat(pend.statusCode()).as(pend.body()).isEqualTo(200);
        assertThat(pend.body()).contains("\"orderNo\":\"" + no + "\"").contains("\"pendingCount\":2");   // 2개 주문 = 주문 상품 2줄 = 적립 예정 2건
        assertThat(admin.get("/api/admin/points/search?memberId=" + memberId).body()).contains("\"tab\":\"AVAILABLE\"");

        // 회원 정보 조회 필터: 아이디 로그인 · 정상 · 오늘 가입 → 주문 수·구매 금액이 보여요
        var cust = admin.get("/api/admin/customers?q=%23" + memberId + "&status=ACTIVE&loginType=OWN&joinedFrom=" + today + "&joinedTo=" + today);
        assertThat(cust.statusCode()).as(cust.body()).isEqualTo(200);
        assertThat(cust.body()).contains("\"memberId\":" + memberId).contains("\"orders\":1");
        assertThat(admin.get("/api/admin/customers?q=%23" + memberId + "&loginType=NAVER").body()).contains("\"total\":0");
        assertThat(admin.get("/api/admin/members/overview").statusCode()).isEqualTo(200);
        assertThat(new TestBrowser(port).get("/api/admin/members/overview").statusCode()).isEqualTo(401);

        // 마이 페이지 주문 처리 현황: 결제한 주문은 배송 준비중, 남은 로그인 없이는 401
        var mine = lastMember.b().get("/api/me/order-summary");
        assertThat(mine.statusCode()).as(mine.body()).isEqualTo(200);
        assertThat(mine.body()).contains("\"preparing\":1").contains("\"canceled\":0").contains("\"totalOrders\":1");
        assertThat(new TestBrowser(port).get("/api/me/order-summary").statusCode()).isEqualTo(401);
        var member = lastMember;

        // 취소·반품 순위: 관리자 결제 취소 1건 → 이 상품 취소 2개
        var r = admin.post("/api/admin/orders/" + no + "/cancel-payment", "{\"reasonCode\":\"CUSTOMER_CANCEL\",\"reason\":\"고객 요청\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(stats.claimRank(superA, today, today, "QTY", 100)).anyMatch(x -> x.productCode().equals(code) && x.canceled() >= 2 && x.sold() >= 2);
        assertThat(member.b().get("/api/me/order-summary").body()).contains("\"preparing\":0").contains("\"canceled\":1");
    }
}
