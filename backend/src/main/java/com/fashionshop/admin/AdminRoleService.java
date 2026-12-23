package com.fashionshop.admin;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 역할 권한 관리 (최고 관리자만, 설계 10 표 3~5).
 * - 역할 권한은 고치지 않고 "새 버전 행"(부여/회수 + 한도)을 넣어요(AD-32). 지금 적용 중인 것은 (역할, 권한)마다 시작이 지난 최신 행이에요(AD-39)
 * - 승인 권한은 부여할 때 한도가 필수, 승인 권한이 아니면 한도 없음(AD-68, admin_role_permission CHECK와 같은 규칙)
 * - 역할 중지는 그 역할 관리자가 없을 때만, 중지하면 부여 중인 권한마다 회수 행(AD-30)
 * - 최고 관리자 역할은 바꾸지 않아요: 잘못 회수하면 아무도 권한을 되돌릴 수 없게 돼서예요(내 판단)
 * - 바꾼 내용은 T25가 감사 로그에 남겨요(사유 필수, AD-37). 바꾼 권한은 그 역할 관리자의 다음 요청부터 바로 적용돼요
 */
@Service
public class AdminRoleService {

    private final JdbcClient jdbc;
    private final DbSession dbSession;
    private final AdminSessionService sessions;

    public AdminRoleService(JdbcClient jdbc, DbSession dbSession, AdminSessionService sessions) {
        this.jdbc = jdbc;
        this.dbSession = dbSession;
        this.sessions = sessions;
    }

    public record Role(String code, String name, boolean superAdmin, boolean active, long admins) {
    }

    public record Permission(String code, String name, String group, boolean approval, String limitUnit, boolean privacy, String description) {
    }

    /** 지금 적용 중인 역할 권한. granted=false면 회수 행이 최신 */
    public record Grant(String role, String permission, boolean granted, BigDecimal limit, LocalDateTime since, String by) {
    }

    public record Matrix(List<Role> roles, List<Permission> permissions, List<Grant> grants) {
    }

    @Transactional(readOnly = true)
    public Matrix matrix(ActiveAdmin admin) {
        requireSuper(admin);
        List<Role> roles = jdbc.sql("""
                SELECT r.role_code, r.role_name, r.is_super_admin, r.status = 'USE_STATUS.ACTIVE' AS active,
                       (SELECT COUNT(*) FROM admin a WHERE a.role_id = r.role_id) AS admins
                  FROM admin_role r ORDER BY r.role_id""")
                .query((rs, i) -> new Role(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4), rs.getLong(5))).list();
        List<Permission> perms = jdbc.sql("""
                SELECT p.permission_code, p.permission_name, SUBSTRING_INDEX(p.permission_group_type, '.', -1), p.is_approval_permission,
                       SUBSTRING_INDEX(p.limit_unit_type, '.', -1), p.is_privacy_permission, p.permission_description
                  FROM admin_permission p WHERE p.status = 'USE_STATUS.ACTIVE' ORDER BY p.permission_id""")
                .query((rs, i) -> new Permission(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getString(5),
                        rs.getBoolean(6), rs.getString(7))).list();
        List<Grant> grants = jdbc.sql("""
                SELECT r.role_code, p.permission_code, rp.status = 'ROLE_PERMISSION_STATUS.GRANTED', rp.limit_value, rp.start_at,
                       (SELECT a.admin_name FROM admin a WHERE CONCAT('ADMIN:', a.admin_id) = rp.created_by) AS by_name
                  FROM admin_role_permission rp
                  JOIN admin_role r ON r.role_id = rp.role_id JOIN admin_permission p ON p.permission_id = rp.permission_id
                 WHERE rp.start_at = (SELECT MAX(x.start_at) FROM admin_role_permission x
                                       WHERE x.role_id = rp.role_id AND x.permission_id = rp.permission_id AND x.start_at <= NOW(3))""")
                .query((rs, i) -> new Grant(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBigDecimal(4),
                        rs.getTimestamp(5).toLocalDateTime(), rs.getString(6))).list();
        return new Matrix(roles, perms, grants);
    }

    /** 부여·회수·한도 변경: 새 버전 행 1줄 */
    @Transactional
    public void change(ActiveAdmin admin, String roleCode, String permissionCode, boolean grant, BigDecimal limit, String reason, String otp) {
        String why = check(admin, reason, otp);
        Map<String, Object> role = role(roleCode);
        if (truthy(role.get("is_super_admin"))) throw new BusinessRuleException("최고 관리자 역할의 권한은 바꾸지 않아요 (잘못 회수하면 되돌릴 사람이 없어져요)");
        if (!"USE_STATUS.ACTIVE".equals(role.get("status"))) throw new BusinessRuleException("중지된 역할이에요. 먼저 역할을 다시 사용해 주세요");
        Map<String, Object> perm = jdbc.sql("SELECT permission_id, is_approval_permission FROM admin_permission WHERE permission_code = ? AND status = 'USE_STATUS.ACTIVE'")
                .param(permissionCode).query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("권한을 찾을 수 없어요"));
        boolean approval = truthy(perm.get("is_approval_permission"));
        BigDecimal value = null;
        if (grant && approval) {
            if (limit == null || limit.signum() <= 0) throw new BusinessRuleException("승인 권한은 한도를 0보다 크게 적어 주세요 (AD-68)");
            if (limit.compareTo(new BigDecimal("9999999999999")) > 0) throw new BusinessRuleException("한도가 너무 커요");
            value = limit;
        }
        long roleId = ((Number) role.get("role_id")).longValue();
        long permId = ((Number) perm.get("permission_id")).longValue();
        Map<String, Object> now = latest(roleId, permId);
        boolean nowGranted = now != null && "ROLE_PERMISSION_STATUS.GRANTED".equals(now.get("status"));
        BigDecimal nowLimit = now == null || now.get("limit_value") == null ? null : new BigDecimal(now.get("limit_value").toString());
        if (nowGranted == grant && (!grant || sameLimit(nowLimit, value))) throw new BusinessRuleException("지금과 같아요");
        if (!grant && now == null) throw new BusinessRuleException("부여한 적 없는 권한이에요");
        audit(admin, (grant ? (nowGranted ? "한도 변경 " : "권한 부여 ") : "권한 회수 ") + roleCode + " " + permissionCode + ": " + why);
        insertRow(roleId, permId, grant, value, admin);
    }

    /** 역할 중지 (AD-30) 또는 다시 사용. 다시 사용해도 회수한 권한은 그대로라서 필요한 권한을 다시 부여해요 */
    @Transactional
    public void setActive(ActiveAdmin admin, String roleCode, boolean active, String reason, String otp) {
        String why = check(admin, reason, otp);
        Map<String, Object> role = role(roleCode);
        if (truthy(role.get("is_super_admin"))) throw new BusinessRuleException("최고 관리자 역할은 중지할 수 없어요");
        long roleId = ((Number) role.get("role_id")).longValue();
        boolean nowActive = "USE_STATUS.ACTIVE".equals(role.get("status"));
        if (nowActive == active) throw new BusinessRuleException(active ? "이미 사용 중인 역할이에요" : "이미 중지된 역할이에요");
        if (!active) {
            long admins = jdbc.sql("SELECT COUNT(*) FROM admin WHERE role_id = ?").param(roleId).query(Long.class).single();
            if (admins > 0) throw new BusinessRuleException("[AD-30] 이 역할 관리자가 " + admins + "명 있어요. 다른 역할로 옮긴 뒤 중지해 주세요");
        }
        audit(admin, (active ? "역할 다시 사용 " : "역할 중지 ") + roleCode + ": " + why);
        jdbc.sql("UPDATE admin_role SET status = ?, updated_by = ? WHERE role_id = ?")
                .params(active ? "USE_STATUS.ACTIVE" : "USE_STATUS.DISABLED", "ADMIN:" + admin.adminId(), roleId).update();
        if (!active) {   // 부여 중인 권한마다 회수 행
            for (Long permId : jdbc.sql("SELECT permission_id FROM admin_permission").query(Long.class).list()) {
                Map<String, Object> now = latest(roleId, permId);
                if (now != null && "ROLE_PERMISSION_STATUS.GRANTED".equals(now.get("status"))) insertRow(roleId, permId, false, null, admin);
            }
        }
    }

    // ================================================================ 도우미

    private Map<String, Object> role(String roleCode) {
        return jdbc.sql("SELECT role_id, is_super_admin, status FROM admin_role WHERE role_code = ?").param(roleCode)
                .query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("역할을 찾을 수 없어요"));
    }

    private Map<String, Object> latest(long roleId, long permId) {
        return jdbc.sql("""
                SELECT status, limit_value FROM admin_role_permission
                 WHERE role_id = ? AND permission_id = ? AND start_at <= NOW(3) ORDER BY start_at DESC LIMIT 1""")
                .params(roleId, permId).query().listOfRows().stream().findFirst().orElse(null);
    }

    /** 시작 일시 = 지금(DB 시계). 같은 밀리초에 두 번 누르면 PK가 막아요(AD-32) */
    private void insertRow(long roleId, long permId, boolean grant, BigDecimal limit, ActiveAdmin admin) {
        String by = "ADMIN:" + admin.adminId();
        jdbc.sql("""
                INSERT INTO admin_role_permission (role_id, permission_id, start_at, limit_value, status, created_by, updated_by)
                VALUES (?, ?, NOW(3), ?, ?, ?, ?)""")
                .params(roleId, permId, limit, grant ? "ROLE_PERMISSION_STATUS.GRANTED" : "ROLE_PERMISSION_STATUS.REVOKED", by, by).update();
    }

    private String check(ActiveAdmin admin, String reason, String otp) {
        requireSuper(admin);
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) throw new BusinessRuleException("사유를 적어 주세요");
        if (why.length() > 200) throw new BusinessRuleException("사유는 200자까지예요");
        if (!admin.mfaRecent()) {
            if (otp == null || otp.isBlank()) throw new BusinessRuleException("OTP_REQUIRED: 권한을 바꾸려면 OTP를 다시 입력해 주세요 (10분 동안 유지)");
            sessions.reverify(admin, otp);
        }
        return why;
    }

    private void audit(ActiveAdmin admin, String reason) {
        dbSession.set(DbSession.ADMIN_ID, admin.adminId());
        dbSession.set(DbSession.AUDIT_REASON, reason.length() > 250 ? reason.substring(0, 250) : reason);
    }

    private static boolean sameLimit(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static boolean truthy(Object v) {
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    private static void requireSuper(ActiveAdmin admin) {
        if (admin == null || !admin.superAdmin()) throw new BusinessRuleException("[AD-14] 역할 권한은 최고 관리자만 바꿀 수 있어요");
    }
}
