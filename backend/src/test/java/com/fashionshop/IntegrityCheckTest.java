package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.check.IntegrityCheckService;
import com.fashionshop.common.error.BusinessRuleException;

/** 정기 점검: 모든 점검 쿼리가 돌고, 정상 주문은 걸리지 않고, 일부러 어긋낸 데이터는 걸려요 */
class IntegrityCheckTest extends AdminOrderTestBase {

    @Autowired IntegrityCheckService checks;

    @Test
    void 모든_점검이_오류_없이_돌고_정상_주문은_걸리지_않는다() throws Exception {
        String orderNo = order(1, true);   // 회원이 결제까지 끝낸 정상 주문
        var r = checks.runNow(superA);
        assertThat(r.errors()).as("쿼리 오류: %s", r.items().stream().filter(i -> i.error() != null).map(i -> i.id()).toList()).isZero();
        assertThat(r.total()).isGreaterThanOrEqualTo(45);
        for (var i : r.items()) assertThat(i.samples()).as(i.id() + " " + i.title()).noneMatch(s -> s.contains(orderNo));
        assertThat(checks.latest(superA).checkedAt()).isEqualTo(r.checkedAt());   // 마지막 결과를 다시 돌리지 않고 줘요
    }

    @Test
    void 일부러_어긋낸_데이터를_찾아낸다() throws Exception {
        long member = member().id();
        String hash = Long.toHexString(System.nanoTime()).repeat(8).substring(0, 64);
        jdbc.update("""
                INSERT INTO session (customer_id, customer_type, session_type, session_token_hash, is_remember_login, login_method_type, expires_at, status,
                       created_at, created_by, updated_at, updated_by)
                VALUES (?, 'CUSTOMER_TYPE.MEMBER', 'SESSION_TYPE.LOGIN', ?, 0, 'LOGIN_METHOD_TYPE.OWN', NOW(3) - INTERVAL 200 DAY + INTERVAL 12 HOUR, 'SESSION_STATUS.ENDED',
                       NOW(3) - INTERVAL 200 DAY, 'test', NOW(3) - INTERVAL 200 DAY, 'test')""", member, hash);
        try {
            var c100 = checks.run().items().stream().filter(i -> i.id().equals("C-100")).findFirst().orElseThrow();
            assertThat(c100.count()).isGreaterThanOrEqualTo(1);
            assertThat(c100.samples()).isNotEmpty().allMatch(s -> s.startsWith("세션 "));
        } finally {
            jdbc.update("DELETE FROM session WHERE session_token_hash = ?", hash);
        }
    }

    @Test
    void 관리자_화면_API로_보고_다시_돌린다() throws Exception {
        var sup = loggedInAdmin("SUPER");
        var get = sup.get("/api/admin/integrity");
        assertThat(get.statusCode()).isEqualTo(200);
        assertThat(get.body()).contains("\"items\"").contains("C-100");
        assertThat(sup.post("/api/admin/integrity/run", "{}").statusCode()).isEqualTo(200);
        assertThat(loggedInAdmin("CS").get("/api/admin/integrity").statusCode()).isBetween(400, 403);
    }

    @Test
    void 최고_관리자가_아니면_볼_수_없다() {
        assertThatThrownBy(() -> checks.latest(cs)).isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> checks.runNow(cs)).isInstanceOf(BusinessRuleException.class);
    }
}
