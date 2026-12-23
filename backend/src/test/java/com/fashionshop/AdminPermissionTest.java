package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.admin.AdminAllowedIps;
import com.fashionshop.admin.AdminPermissions;
import com.fashionshop.admin.AdminRoleService;
import com.fashionshop.admin.AdminSessionService;
import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/** 관리자 권한: DB의 역할 권한이 처음 값(앱에 있던 역할 목록)과 같고, 바꾸면 새 버전 행으로 바로 적용돼요 (AD-30·32·39·68) */
class AdminPermissionTest extends AdminOrderTestBase {

    @Autowired AdminSessionService sessions;
    @Autowired AdminRoleService roles;
    @Autowired AdminAllowedIps allowedIps;
    @Autowired com.fashionshop.benefit.AdminBenefitService benefitAdmin;
    @Autowired TransactionTemplate tx;
    @Autowired DbSession dbSession;

    @Test
    void 처음_역할_권한은_앱에_있던_역할_목록과_같다() {
        for (String role : List.of("SUPER", "PRODUCT_MD", "CS", "WAREHOUSE", "FINANCE", "MARKETING")) {
            long roleId = jdbc.queryForObject("SELECT role_id FROM admin_role WHERE role_code = ?", Long.class, role);
            var db = sessions.permissionsOf(roleId);
            var expected = AdminPermissions.defaults(role);
            assertThat(db.keySet()).as(role).containsExactlyInAnyOrderElementsOf(expected.keySet());
            expected.forEach((k, v) -> assertThat(db.get(k)).as(role + " " + k).isEqualByComparingTo(v));
        }
        assertThat(sessions.permissionsOf(jdbc.queryForObject("SELECT role_id FROM admin_role WHERE role_code = 'CS'", Long.class)))
                .containsEntry(AdminPermissions.POINT_GRANT, new BigDecimal("50000.00"));
    }

    @Test
    void 부여_회수는_새_버전_행으로_바로_적용되고_감사_로그가_남는다() {
        String role = testRole();
        long roleId = jdbc.queryForObject("SELECT role_id FROM admin_role WHERE role_code = ?", Long.class, role);
        assertThat(sessions.permissionsOf(roleId)).isEmpty();

        roles.change(superA, role, AdminPermissions.COUPON_ISSUE, true, null, "시험 부여", null);
        assertThat(sessions.permissionsOf(roleId)).containsOnlyKeys(AdminPermissions.COUPON_ISSUE);
        assertThatThrownBy(() -> roles.change(superA, role, AdminPermissions.COUPON_ISSUE, true, null, "또", null))
                .hasMessageContaining("같아요");

        sleep();
        roles.change(superA, role, AdminPermissions.COUPON_ISSUE, false, null, "시험 회수", null);
        assertThat(sessions.permissionsOf(roleId)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_role_permission WHERE role_id = ?", Integer.class, roleId)).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT change_reason FROM audit_log WHERE target_table = 'AUDIT_TARGET_TABLE.ADMIN_ROLE_PERMISSION'
                   AND target_key_text LIKE ? ORDER BY audit_log_id""", String.class, "role_id=" + roleId + ",%"))
                .hasSize(2).allMatch(r -> r.contains(role)).anyMatch(r -> r.startsWith("권한 회수"));
    }

    @Test
    void 승인_권한은_한도가_필수이고_지급_한도로_쓰인다() throws Exception {
        String role = testRole();
        long roleId = jdbc.queryForObject("SELECT role_id FROM admin_role WHERE role_code = ?", Long.class, role);
        assertThatThrownBy(() -> roles.change(superA, role, AdminPermissions.POINT_GRANT, true, null, "한도 없음", null))
                .hasMessageContaining("한도");
        roles.change(superA, role, AdminPermissions.POINT_GRANT, true, new BigDecimal("1000"), "한도 1,000P", null);
        ActiveAdmin a = new ActiveAdmin(writer, 0, role, false, false, true, true, sessions.permissionsOf(roleId));
        long member = member().id();
        assertThatThrownBy(() -> benefitAdmin.grant(a, member, 1001, "EVENT", "한도 넘음")).hasMessageContaining("1~1,000P");
        benefitAdmin.grant(a, member, 1000, "EVENT", "한도 안");

        // 권한이 없는 역할은 지급 불가 (전에는 역할 코드 목록으로 막던 것)
        ActiveAdmin none = new ActiveAdmin(writer, 0, role, false, false, true, true, java.util.Map.of());
        assertThatThrownBy(() -> benefitAdmin.grant(none, member, 10, "EVENT", "권한 없음")).isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void 역할_중지는_관리자가_없을_때만이고_부여_권한마다_회수_행이_생긴다() throws Exception {
        String role = testRole();
        long roleId = jdbc.queryForObject("SELECT role_id FROM admin_role WHERE role_code = ?", Long.class, role);
        roles.change(superA, role, AdminPermissions.ORDER_VIEW, true, null, "시험", null);
        roles.change(superA, role, AdminPermissions.STATS_VIEW, true, null, "시험", null);
        sleep();
        roles.setActive(superA, role, false, "쓰지 않는 역할", null);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM admin_role_permission WHERE role_id = ? AND status = 'ROLE_PERMISSION_STATUS.REVOKED'""", Integer.class, roleId)).isEqualTo(2);
        assertThat(sessions.permissionsOf(roleId)).isEmpty();
        assertThatThrownBy(() -> roles.change(superA, role, AdminPermissions.ORDER_VIEW, true, null, "중지 중", null)).hasMessageContaining("중지");
        roles.setActive(superA, role, true, "다시 사용", null);

        admins.createActiveStaff(writer, "perm" + System.nanoTime() % 100000 + "@example.com", "권한시험", null, role, "test-admin-password-1234");
        assertThatThrownBy(() -> roles.setActive(superA, role, false, "관리자 있음", null)).hasMessageContaining("AD-30");
    }

    @Test
    void 최고_관리자_역할은_바꾸지_않고_최고_관리자만_바꾼다() {
        assertThatThrownBy(() -> roles.change(superA, "SUPER", AdminPermissions.AGENT_MANAGE, false, null, "회수", null))
                .hasMessageContaining("최고 관리자 역할");
        assertThatThrownBy(() -> roles.change(cs, "CS", AdminPermissions.COUPON_ISSUE, false, null, "회수", null))
                .hasMessageContaining("AD-14");
        assertThatThrownBy(() -> roles.matrix(cs)).isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> roles.change(superA, "CS", AdminPermissions.COUPON_ISSUE, false, null, " ", null)).hasMessageContaining("사유");
    }

    @Test
    void 화면_API와_내_정보의_권한_목록() throws Exception {
        var sup = loggedInAdmin("SUPER");
        var get = sup.get("/api/admin/roles");
        assertThat(get.statusCode()).isEqualTo(200);
        assertThat(get.body()).contains("\"point.grant\"").contains("\"grants\"");
        var me = loggedInAdmin("CS").get("/api/admin/me");
        assertThat(me.body()).contains("\"permissions\"").contains("\"payment.cancel\"").doesNotContain("\"product.edit\"");
        assertThat(loggedInAdmin("CS").get("/api/admin/roles").statusCode()).isBetween(400, 403);
    }

    @Test
    void 허용_IP는_공통_코드의_CIDR로_판단한다() {
        assertThat(allowedIps.ranges()).contains("127.0.0.1/32", "::1/128");
        assertThat(allowedIps.allows("127.0.0.1")).isTrue();
        assertThat(allowedIps.allows("0:0:0:0:0:0:0:1")).isTrue();
        assertThat(allowedIps.allows("10.0.0.1")).isFalse();
        assertThat(AdminAllowedIps.contains("203.0.113.0/24", "203.0.113.77")).isTrue();
        assertThat(AdminAllowedIps.contains("203.0.113.0/24", "203.0.114.1")).isFalse();
        assertThat(AdminAllowedIps.contains("10.0.0.0/8", "10.255.1.2")).isTrue();
        assertThat(AdminAllowedIps.contains("2001:db8::/32", "2001:db8:1::5")).isTrue();
        assertThat(AdminAllowedIps.contains("2001:db8::/32", "10.0.0.1")).isFalse();
        assertThat(AdminAllowedIps.contains("잘못된 값", "10.0.0.1")).isFalse();
    }

    /** 시험용 역할 1개 (기본 역할을 바꾸면 다른 테스트에 영향이 가서 따로 만들어요) */
    private String testRole() {
        String code = "T" + Long.toString(System.nanoTime(), 36).toUpperCase();
        tx.executeWithoutResult(s -> {
            dbSession.set(DbSession.ADMIN_ID, writer);
            dbSession.set(DbSession.AUDIT_REASON, "권한 시험 역할");
            jdbc.update("INSERT INTO admin_role (role_code, role_name, created_by, updated_by) VALUES (?, '시험 역할', 'test', 'test')", code);
        });
        return code;
    }

    /** 버전 행 시작 일시(밀리초)가 겹치지 않게 */
    private static void sleep() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
