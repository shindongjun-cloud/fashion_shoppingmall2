package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.stats.AdminStatsService;

/** 통계: 오늘 결제한 주문이 오늘 매출·판매 순위·구매 상위 회원에 잡히는지, 권한, 기간 검사 */
class StatsTest extends AdminOrderTestBase {

    @Autowired AdminStatsService stats;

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
}
