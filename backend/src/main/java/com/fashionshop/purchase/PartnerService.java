package com.fashionshop.purchase;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 거래처 (축소 설계 02-product 13. 거래처, P-20).
 * 발주 상대 공장·공급사. 거래 중지면 새 발주를 만들거나 확정할 수 없어요. 지우지 않고 중지만 해요(지난 발주가 가리켜서)
 */
@Service
public class PartnerService {

    static final Set<String> VIEW_ROLES = Set.of("SUPER", "WAREHOUSE", "PRODUCT_MD", "CS", "FINANCE");
    static final Set<String> EDIT_ROLES = Set.of("SUPER", "PRODUCT_MD");

    private final JdbcClient jdbc;
    private final DbSession session;

    public PartnerService(JdbcClient jdbc, DbSession session) {
        this.jdbc = jdbc;
        this.session = session;
    }

    public record PartnerRow(long id, String name, String businessNo, String phone, String email, String status, LocalDateTime createdAt,
                             long openOrders, long totalOrders) {
    }

    public record PartnerForm(String name, String businessNo, String phone, String email) {
    }

    @Transactional(readOnly = true)
    public List<PartnerRow> list(ActiveAdmin admin) {
        require(admin, VIEW_ROLES, "거래처는 최고 관리자·물류센터·상품 MD·고객센터·재무 역할만 볼 수 있어요");
        return jdbc.sql("""
                SELECT p.partner_id, p.partner_name, p.business_no, p.main_phone, p.main_email, p.status, p.created_at,
                       (SELECT COUNT(*) FROM purchase_order o WHERE o.supplier_partner_id = p.partner_id
                           AND o.status IN ('PURCHASE_ORDER_STATUS.DRAFT', 'PURCHASE_ORDER_STATUS.CONFIRMED', 'PURCHASE_ORDER_STATUS.PARTIAL_RECEIVED')) AS open_orders,
                       (SELECT COUNT(*) FROM purchase_order o WHERE o.supplier_partner_id = p.partner_id) AS total_orders
                  FROM partner p ORDER BY p.status, p.partner_name""")
                .query((rs, i) -> new PartnerRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        code(rs.getString(6)), rs.getTimestamp(7).toLocalDateTime(), rs.getLong(8), rs.getLong(9)))
                .list();
    }

    @Transactional
    public long create(ActiveAdmin admin, PartnerForm f) {
        require(admin, EDIT_ROLES, "거래처 등록·수정은 최고 관리자·상품 MD 역할만 할 수 있어요");
        Clean c = clean(f);
        String by = actor(admin);
        try {
            jdbc.sql("""
                    INSERT INTO partner (partner_name, business_no, main_phone, main_email, created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?)""")
                    .params(c.name, c.businessNo, c.phone, c.email, by, by).update();
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("[P-20] 이미 등록된 사업자등록번호예요");
        }
        return jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    @Transactional
    public void update(ActiveAdmin admin, long id, PartnerForm f) {
        require(admin, EDIT_ROLES, "거래처 등록·수정은 최고 관리자·상품 MD 역할만 할 수 있어요");
        Clean c = clean(f);
        try {
            int n = jdbc.sql("UPDATE partner SET partner_name = ?, business_no = ?, main_phone = ?, main_email = ?, updated_by = ? WHERE partner_id = ?")
                    .params(c.name, c.businessNo, c.phone, c.email, actor(admin), id).update();
            if (n == 0) throw new BusinessRuleException("거래처를 찾지 못했어요");
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("[P-20] 이미 등록된 사업자등록번호예요");
        }
    }

    /** 거래 중지·재개. 중지해도 이미 확정한 발주의 입고는 받을 수 있어요(물건은 오고 있으니까) */
    @Transactional
    public void setActive(ActiveAdmin admin, long id, boolean active) {
        require(admin, EDIT_ROLES, "거래처 등록·수정은 최고 관리자·상품 MD 역할만 할 수 있어요");
        int n = jdbc.sql("UPDATE partner SET status = ?, updated_by = ? WHERE partner_id = ?")
                .params(active ? "PARTNER_STATUS.ACTIVE" : "PARTNER_STATUS.SUSPENDED", actor(admin), id).update();
        if (n == 0) throw new BusinessRuleException("거래처를 찾지 못했어요");
    }

    // ------------------------------------------------------------------ 검사

    private record Clean(String name, String businessNo, String phone, String email) {
    }

    private Clean clean(PartnerForm f) {
        List<String> problems = new ArrayList<>();
        String name = f.name() == null ? "" : f.name().strip();
        if (name.isEmpty() || name.length() > 100) problems.add("거래처 이름을 적어 주세요 (100자까지)");
        String biz = f.businessNo() == null ? "" : f.businessNo().replaceAll("[^0-9]", "");
        if (!biz.isEmpty() && !validBusinessNo(biz)) problems.add("[P-20] 사업자등록번호가 올바르지 않아요 (숫자 10자리, 끝자리 검증)");
        String phone = f.phone() == null ? "" : f.phone().strip();
        if (!phone.isEmpty() && !phone.matches("[0-9-]{8,20}")) problems.add("전화번호는 숫자와 '-'만 적어 주세요");
        String email = f.email() == null ? "" : f.email().strip();
        if (!email.isEmpty() && (email.length() > 200 || !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))) problems.add("이메일 형식이 아니에요");
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
        return new Clean(name, biz.isEmpty() ? null : biz, phone.isEmpty() ? null : phone, email.isEmpty() ? null : email);
    }

    /** 사업자등록번호 끝자리(검증 숫자) 확인: 가중치 1,3,7,1,3,7,1,3,5 (국세청 공개 규칙, 검증 필요) */
    public static boolean validBusinessNo(String digits) {
        if (digits == null || !digits.matches("\\d{10}")) return false;
        int[] w = {1, 3, 7, 1, 3, 7, 1, 3, 5};
        int sum = 0;
        for (int i = 0; i < 9; i++) sum += (digits.charAt(i) - '0') * w[i];
        sum += ((digits.charAt(8) - '0') * 5) / 10;
        return (10 - sum % 10) % 10 == digits.charAt(9) - '0';
    }

    String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    static void require(ActiveAdmin admin, Set<String> roles, String message) {
        if (admin == null || !roles.contains(admin.roleCode())) throw new BusinessRuleException(message);
    }

    static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }
}
