package com.fashionshop.order;

import static com.fashionshop.order.AdminOrderService.VIEW_ROLES;
import static com.fashionshop.order.AdminOrderService.require;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.order.AdminOrderService.Page;
import com.fashionshop.order.AdminOrderService.Search;

/**
 * 취소·환불 목록 (카페24 "취소/교환/반품/환불" 참고, 지금은 결제 후 취소만 생겨요).
 * 고객센터가 "환불 언제 돼요?"에 답할 수 있게 클레임·환불 번호, 금액, 상태, 처리자, 사유를 보여 줘요. 보기만 해요.
 * 반품·교환 단계에서 같은 화면에 붙여요.
 */
@Service
public class AdminClaimService {

    private final JdbcClient jdbc;

    public AdminClaimService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ClaimRow(String claimNo, String claimType, String claimStatus, LocalDateTime requestedAt, String requesterType,
                           String requesterName, String channelType, String reasonName, String detail, String orderNo, int itemCount,
                           String refundNo, String refundStatus, Long refundAmount, LocalDateTime refundCompletedAt) {
    }

    /** keyword: 클레임번호·주문번호·환불번호 앞부분. 날짜는 클레임 접수일 */
    @Transactional(readOnly = true)
    public Page<ClaimRow> list(ActiveAdmin admin, Search s) {
        require(admin, VIEW_ROLES, "주문 관리는 최고 관리자·고객센터·물류센터 역할만 볼 수 있어요");
        StringBuilder where = new StringBuilder("WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        LocalDate from = s.from(), to = s.to();
        if (from != null) { where.append(" AND c.requested_at >= ?"); params.add(from.atStartOfDay()); }
        if (to != null) { where.append(" AND c.requested_at < ?"); params.add(to.plusDays(1).atStartOfDay()); }
        String k = s.keyword() == null ? "" : s.keyword().strip();
        if (!k.isEmpty()) {
            where.append(" ").append("""
                     AND (c.claim_no LIKE ? OR o.order_no LIKE ?
                          OR EXISTS (SELECT 1 FROM refund_item ri JOIN refund r ON r.refund_id = ri.refund_id WHERE ri.claim_id = c.claim_id AND r.refund_no LIKE ?))""");
            String like = k.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            params.add(like); params.add(like); params.add(like);
        }
        // 클레임마다 가장 최근 환불 1건 (결제 후 취소는 1건, 재환불이 생기면 최근 것)
        String from_ = """
                 FROM claim c JOIN orders o ON o.order_id = c.order_id
                 LEFT JOIN refund r ON r.refund_id = (SELECT MAX(ri.refund_id) FROM refund_item ri WHERE ri.claim_id = c.claim_id)
                """ + where + " ";
        long total = jdbc.sql("SELECT COUNT(*)" + from_).params(params).query(Long.class).single();
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(s.safeSize());
        pageParams.add((s.safePage() - 1) * s.safeSize());
        List<ClaimRow> rows = jdbc.sql("""
                SELECT c.claim_no, c.claim_type, c.status, c.requested_at, c.requester_type, c.channel_type, c.request_detail, o.order_no,
                       (SELECT a.admin_name FROM admin a WHERE a.admin_id = c.requester_id AND c.requester_type = 'CLAIM_REQUESTER_TYPE.ADMIN_PROXY') AS requester_name,
                       (SELECT cr.claim_reason_name FROM claim_item ci JOIN claim_reason cr ON cr.claim_reason_id = COALESCE(ci.confirmed_reason_id, ci.request_reason_id)
                         WHERE ci.claim_id = c.claim_id ORDER BY ci.claim_item_seq LIMIT 1) AS reason_name,
                       (SELECT COUNT(*) FROM claim_item ci WHERE ci.claim_id = c.claim_id) AS item_count,
                       r.refund_no, r.status AS refund_status, r.refund_total_amount, r.completed_at
                """ + from_ + """
                 ORDER BY c.requested_at DESC, c.claim_id DESC LIMIT ? OFFSET ?""")
                .params(pageParams)
                .query((rs, i) -> new ClaimRow(rs.getString("claim_no"), code(rs.getString("claim_type")), code(rs.getString("status")),
                        ts(rs.getTimestamp("requested_at")), code(rs.getString("requester_type")), rs.getString("requester_name"),
                        code(rs.getString("channel_type")), rs.getString("reason_name"), rs.getString("request_detail"), rs.getString("order_no"),
                        rs.getInt("item_count"), rs.getString("refund_no"), code(rs.getString("refund_status")),
                        rs.getObject("refund_total_amount") == null ? null : rs.getLong("refund_total_amount"), ts(rs.getTimestamp("completed_at"))))
                .list();
        return AdminOrderService.page(rows, s, total);
    }

    /** CLAIM_STATUS.COMPLETED → COMPLETED */
    private static String code(String v) {
        return v == null ? null : v.substring(v.indexOf('.') + 1);
    }

    private static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
