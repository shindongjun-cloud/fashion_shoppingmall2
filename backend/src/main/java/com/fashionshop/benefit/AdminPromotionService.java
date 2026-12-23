package com.fashionshop.benefit;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.OrderService;

/**
 * 관리자 할인 행사 (축소 설계 07-benefit 할인 행사 18칸·대상 상품 9칸, 03-order 주문 상품 행사 칸).
 * - 흐름: 작성 중 → (정률 50% 초과면 승인 대기 → 다른 관리자 승인) → 확정 → 기간이 되면 자동으로 "진행 중"(상태는 확정, 계산)
 * - 확정 뒤에는 조건을 못 고치고(T20), 끝 시각은 조기 종료로만 앞당겨요. 오입력으로 조기 종료하면 그 가격의 결제 대기 주문을 취소해요
 * - 같은 상품에 기간이 겹치는 확정 행사는 1개만(T20). 판매가 = 정가 − 할인(10원 미만 버림, 1원 이상)은 ProductCatalogService.promoJoin
 */
@Service
public class AdminPromotionService {

    static final String EDIT = com.fashionshop.admin.AdminPermissions.PROMOTION_EDIT;
    static final int APPROVAL_RATE = 50;   // 이 할인율을 넘으면 승인 필요 (축소 설계 설정값, ck_promotion_approve)

    private final JdbcClient jdbc;
    private final DbSession session;
    private final OrderService orders;

    public AdminPromotionService(JdbcClient jdbc, DbSession session, OrderService orders) {
        this.jdbc = jdbc;
        this.session = session;
        this.orders = orders;
    }

    // ================================================================ 목록·상세

    /** state = 화면용 상태: 작성 중, 승인 대기, 예정, 진행 중, 종료, 조기 종료, 취소 */
    public record PromotionRow(String code, String name, String target, String discount, LocalDateTime startAt, LocalDateTime endAt,
                               String status, String state, long products, String createdBy, String approvedBy, String displayText) {
    }

    @Transactional(readOnly = true)
    public List<PromotionRow> list(ActiveAdmin admin) {
        AdminBenefitService.require(admin, AdminBenefitService.VIEW);
        return jdbc.sql(SELECT_ROW + " ORDER BY pr.promotion_id DESC").query().listOfRows().stream().map(AdminPromotionService::row).toList();
    }

    public record ProductRow(String productCode, String productName, String categoryName, Long listPrice, Long salePrice, String status,
                             String addSource, LocalDateTime excludedAt) {
    }

    public record PromotionDetail(PromotionRow promotion, String discountType, int discountValue, String targetCustomerType, String endReasonType,
                                  String endReason, boolean needsApproval, List<ProductRow> products, long orderItems) {
    }

    @Transactional(readOnly = true)
    public PromotionDetail detail(ActiveAdmin admin, String code) {
        AdminBenefitService.require(admin, AdminBenefitService.VIEW);
        Map<String, Object> r = find(code);
        long id = num(r, "promotion_id");
        String type = (String) r.get("discount_type");
        int value = (int) num(r, "discount_value");
        // 행사 판매가 = 지금 정가 기준으로 계산해 보여 줘요 (실제 주문은 주문 시각 정가로 계산)
        List<ProductRow> products = jdbc.sql("""
                SELECT p.product_code, p.product_name, c.category_name, lp.list_price, x.status, x.add_source_type, x.excluded_at
                  FROM promotion_product x JOIN product p ON p.product_id = x.product_id JOIN category c ON c.category_id = p.category_id
                  LEFT JOIN LATERAL (SELECT pp.list_price FROM product_price pp WHERE pp.product_id = p.product_id
                         AND pp.status = 'PRICE_STATUS.CONFIRMED' AND pp.start_at <= NOW(3) ORDER BY pp.start_at DESC LIMIT 1) lp ON TRUE
                 WHERE x.promotion_id = ? ORDER BY x.status, c.category_code, p.product_code""").param(id)
                .query((rs, i) -> {
                    Long list = (Long) rs.getObject(4, Long.class);
                    return new ProductRow(rs.getString(1), rs.getString(2), rs.getString(3), list, list == null ? null : list - discount(list, type, value),
                            AdminBenefitService.code(rs.getString(5)), AdminBenefitService.code(rs.getString(6)), ts(rs.getTimestamp(7)));
                }).list();
        long sold = jdbc.sql("SELECT COUNT(*) FROM order_item WHERE promotion_id = ?").param(id).query(Long.class).single();
        return new PromotionDetail(row(r), AdminBenefitService.code(type), value, AdminBenefitService.code((String) r.get("target_customer_type")),
                AdminBenefitService.code((String) r.get("end_reason_type")), (String) r.get("end_reason"), needsApproval(type, value), products, sold);
    }

    /** 할인 금액: 정률 = 정가 × 율의 10원 미만 버림, 정액 = 값. 판매가 1원 이상 (promoJoin과 같은 계산) */
    static long discount(long list, String type, int value) {
        long d = "DISCOUNT_TYPE.RATE".equals(type) ? list * value / 1000 * 10 : value;
        return Math.min(d, list - 1);
    }

    static boolean needsApproval(String type, int value) {
        return "DISCOUNT_TYPE.RATE".equals(type) && value > APPROVAL_RATE;
    }

    // ================================================================ 만들기·고치기 (작성 중일 때만)

    /** code가 비면 PR + 날짜 + 번호. target = ALL | MEMBER, discountType = RATE | AMOUNT */
    public record PromotionForm(String code, String name, String displayText, String target, String discountType, Integer discountValue,
                                LocalDateTime startAt, LocalDateTime endAt) {
    }

    @Transactional
    public String create(ActiveAdmin admin, PromotionForm f) {
        AdminBenefitService.require(admin, EDIT);
        validate(f);
        String by = actor(admin);
        String code = f.code() == null || f.code().isBlank()
                ? "PR" + jdbc.sql("SELECT DATE_FORMAT(NOW(), '%y%m%d')").query(String.class).single() + "-" + (int) (Math.random() * 9000 + 1000)
                : f.code().strip().toUpperCase();
        try {
            jdbc.sql("""
                    INSERT INTO promotion (promotion_code, promotion_name, target_customer_type, discount_type, discount_value, start_at, end_at,
                           display_text, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(code, f.name().strip(), "PROMOTION_TARGET_CUSTOMER_TYPE." + f.target(), "DISCOUNT_TYPE." + f.discountType(), f.discountValue(),
                            f.startAt(), f.endAt(), blankToNull(f.displayText()), by, by).update();
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("행사 코드 " + code + "가 이미 있어요");
        }
        return code;
    }

    @Transactional
    public void update(ActiveAdmin admin, String code, PromotionForm f) {
        AdminBenefitService.require(admin, EDIT);
        validate(f);
        Map<String, Object> r = lock(code);
        if (!"PROMOTION_STATUS.DRAFT".equals(r.get("status"))) throw new BusinessRuleException("작성 중인 행사만 고칠 수 있어요 (승인 대기면 먼저 반려)");
        jdbc.sql("""
                UPDATE promotion SET promotion_name = ?, target_customer_type = ?, discount_type = ?, discount_value = ?, start_at = ?, end_at = ?,
                       display_text = ?, updated_by = ? WHERE promotion_id = ?""")
                .params(f.name().strip(), "PROMOTION_TARGET_CUSTOMER_TYPE." + f.target(), "DISCOUNT_TYPE." + f.discountType(), f.discountValue(),
                        f.startAt(), f.endAt(), blankToNull(f.displayText()), actor(admin), r.get("promotion_id")).update();
    }

    private void validate(PromotionForm f) {
        List<String> problems = new ArrayList<>();
        String name = f.name() == null ? "" : f.name().strip();
        if (name.isEmpty() || name.length() > 100) problems.add("행사 이름을 100자 안으로 적어 주세요");
        if (f.code() != null && !f.code().isBlank() && !f.code().strip().toUpperCase().matches("[A-Z0-9-]{3,30}")) problems.add("행사 코드는 영문 대문자·숫자·- 로 3~30자예요 (예: BF-2026)");
        if (!"ALL".equals(f.target()) && !"MEMBER".equals(f.target())) problems.add("대상 고객(전체·회원만)을 골라 주세요");
        boolean rate = "RATE".equals(f.discountType());
        if (!rate && !"AMOUNT".equals(f.discountType())) problems.add("할인 방식(정률·정액)을 골라 주세요");
        Integer v = f.discountValue();
        if (rate && (v == null || v < 1 || v > 90)) problems.add("할인율은 1~90%예요");
        if (!rate && (v == null || v < 10 || v % 10 != 0)) problems.add("할인 금액은 10원 단위로 10원 이상이에요");
        if (f.startAt() == null || f.endAt() == null || !f.endAt().isAfter(f.startAt())) problems.add("기간(시작 < 끝)을 넣어 주세요");
        if (f.displayText() != null && f.displayText().strip().length() > 200) problems.add("안내 문구는 200자까지예요");
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
    }

    // ================================================================ 대상 상품

    /** productCodes(직접) 또는 categoryCode(조건 일괄: 그 분류와 하위 분류의 판매 중·판매 중지 상품) */
    public record ProductsRequest(List<String> productCodes, String categoryCode) {
    }

    public record AddResult(int added, List<String> skipped) {
    }

    @Transactional
    public AddResult addProducts(ActiveAdmin admin, String code, ProductsRequest req) {
        AdminBenefitService.require(admin, EDIT);
        Map<String, Object> r = lock(code);
        String status = (String) r.get("status");
        if (!Set.of("PROMOTION_STATUS.DRAFT", "PROMOTION_STATUS.CONFIRMED").contains(status)) {
            throw new BusinessRuleException("작성 중·확정 행사에만 상품을 더할 수 있어요 (승인 대기면 먼저 반려)");
        }
        if ("PROMOTION_STATUS.CONFIRMED".equals(status) && !ts(r.get("end_at")).isAfter(now())) throw new BusinessRuleException("끝난 행사예요");
        boolean bulk = req.categoryCode() != null && !req.categoryCode().isBlank();
        List<String> skipped = new ArrayList<>();
        List<long[]> ids = new ArrayList<>();   // {product_id}
        List<String> codes = new ArrayList<>();
        if (bulk) {
            String cat = req.categoryCode().strip().toUpperCase();
            if (jdbc.sql("SELECT COUNT(*) FROM category WHERE category_code = ?").param(cat).query(Long.class).single() == 0) {
                throw new BusinessRuleException("분류 코드 " + cat + "가 없어요");
            }
            jdbc.sql("""
                    SELECT p.product_id, p.product_code FROM product p JOIN category c ON c.category_id = p.category_id
                      LEFT JOIN category pc ON pc.category_id = c.parent_category_id
                     WHERE (c.category_code = ? OR pc.category_code = ?) AND p.status IN ('PRODUCT_STATUS.ON_SALE', 'PRODUCT_STATUS.PAUSED')
                     ORDER BY p.product_id""").params(cat, cat)
                    .query((rs, i) -> { ids.add(new long[] { rs.getLong(1) }); codes.add(rs.getString(2)); return null; }).list();
            if (ids.isEmpty()) throw new BusinessRuleException("그 분류에 판매 중인 상품이 없어요");
        } else {
            for (String c : req.productCodes() == null ? List.<String>of() : req.productCodes()) {
                String pc = c == null ? "" : c.strip().toUpperCase();
                if (pc.isEmpty()) continue;
                var id = jdbc.sql("SELECT product_id FROM product WHERE product_code = ?").param(pc).query(Long.class).optional();
                if (id.isEmpty()) skipped.add(pc + "(없는 상품)");
                else { ids.add(new long[] { id.get() }); codes.add(pc); }
            }
            if (ids.isEmpty() && skipped.isEmpty()) throw new BusinessRuleException("상품 번호를 넣거나 분류를 골라 주세요");
        }
        long promotionId = num(r, "promotion_id");
        String by = actor(admin);
        lockProducts(ids.stream().map(a -> a[0]).toList());
        int added = 0;
        for (int i = 0; i < ids.size(); i++) {
            long productId = ids.get(i)[0];
            String pc = codes.get(i);
            String why = amountProblem(r, productId);
            if (why != null) { skipped.add(pc + "(" + why + ")"); continue; }
            boolean exists = jdbc.sql("SELECT COUNT(*) FROM promotion_product WHERE promotion_id = ? AND product_id = ?").params(promotionId, productId)
                    .query(Long.class).single() > 0;
            if (exists) { skipped.add(pc + "(이미 대상)"); continue; }
            try {
                jdbc.sql("""
                        INSERT INTO promotion_product (promotion_id, product_id, add_source_type, created_by, updated_by)
                        VALUES (?, ?, ?, ?, ?)""").params(promotionId, productId, bulk ? "ADD_SOURCE_TYPE.BULK_CONDITION" : "ADD_SOURCE_TYPE.MANUAL", by, by)
                        .update();
                added++;
            } catch (DataAccessException e) {
                if (!String.valueOf(e.getMessage()).contains("[T20]")) throw e;
                skipped.add(pc + "(같은 기간에 다른 확정 행사가 있어요)");
            }
        }
        return new AddResult(added, skipped);
    }

    /** 작성 중이면 대상에서 지우고, 확정 뒤면 "제외"(행은 판매된 주문의 근거라 남겨요) */
    @Transactional
    public void removeProduct(ActiveAdmin admin, String code, String productCode) {
        AdminBenefitService.require(admin, EDIT);
        Map<String, Object> r = lock(code);
        String status = (String) r.get("status");
        String by = actor(admin);
        long promotionId = num(r, "promotion_id");
        Long productId = jdbc.sql("SELECT product_id FROM product WHERE product_code = ?").param(productCode).query(Long.class).optional()
                .orElseThrow(() -> new BusinessRuleException("상품을 찾을 수 없어요"));
        int n;
        if ("PROMOTION_STATUS.DRAFT".equals(status)) {
            n = jdbc.sql("DELETE FROM promotion_product WHERE promotion_id = ? AND product_id = ?").params(promotionId, productId).update();
        } else if ("PROMOTION_STATUS.CONFIRMED".equals(status)) {
            n = jdbc.sql("""
                    UPDATE promotion_product SET status = 'PROMOTION_PRODUCT_STATUS.EXCLUDED', excluded_at = NOW(3), updated_by = ?
                     WHERE promotion_id = ? AND product_id = ? AND status = 'PROMOTION_PRODUCT_STATUS.APPLIED'""").params(by, promotionId, productId).update();
        } else {
            throw new BusinessRuleException("작성 중·확정 행사에서만 상품을 뺄 수 있어요");
        }
        if (n == 0) throw new BusinessRuleException("이 행사의 적용 중인 대상 상품이 아니에요");
    }

    // ================================================================ 상태 바꾸기

    /**
     * action: SUBMIT(승인 요청) · APPROVE(승인 = 확정) · REJECT(반려 → 작성 중) · CONFIRM(확정, 승인이 필요 없을 때) · CANCEL(시작 전 취소) · END(조기 종료)
     * END는 reasonType(MISTAKE·QUALITY·ETC)·reason 필수. MISTAKE면 이 행사 가격으로 만든 결제 대기 주문을 취소해요
     */
    public record ActionRequest(String action, String reasonType, String reason) {
    }

    public record ActionResult(String status, int canceledOrders, int skippedOrders) {
    }

    @Transactional
    public ActionResult act(ActiveAdmin admin, String code, ActionRequest req) {
        AdminBenefitService.require(admin, EDIT);
        Map<String, Object> r = lock(code);
        long id = num(r, "promotion_id");
        String status = (String) r.get("status");
        String type = (String) r.get("discount_type");
        int value = (int) num(r, "discount_value");
        LocalDateTime start = ts(r.get("start_at"));
        LocalDateTime end = ts(r.get("end_at"));
        LocalDateTime now = now();
        String by = actor(admin);
        String action = req.action() == null ? "" : req.action();
        switch (action) {
            case "SUBMIT" -> {
                if (!"PROMOTION_STATUS.DRAFT".equals(status)) throw new BusinessRuleException("작성 중인 행사만 승인을 요청해요");
                if (!needsApproval(type, value)) throw new BusinessRuleException("할인율 " + APPROVAL_RATE + "% 이하는 승인 없이 바로 확정해요");
                readyToConfirm(r, id, end, now);
                setStatus(id, "PENDING_APPROVAL", by);
            }
            case "REJECT" -> {
                if (!"PROMOTION_STATUS.PENDING_APPROVAL".equals(status)) throw new BusinessRuleException("승인 대기인 행사만 반려해요");
                setStatus(id, "DRAFT", by);
            }
            case "APPROVE", "CONFIRM" -> {
                boolean approve = "APPROVE".equals(action);
                if (approve && !"PROMOTION_STATUS.PENDING_APPROVAL".equals(status)) throw new BusinessRuleException("승인 대기인 행사만 승인해요");
                if (!approve && !"PROMOTION_STATUS.DRAFT".equals(status)) throw new BusinessRuleException("작성 중인 행사만 확정해요");
                if (!approve && needsApproval(type, value)) {
                    throw new BusinessRuleException("할인율이 " + APPROVAL_RATE + "%를 넘어서 다른 관리자의 승인이 필요해요 ([승인 요청])");
                }
                if (approve && ("ADMIN:" + admin.adminId()).equals(r.get("created_by"))) {
                    throw new BusinessRuleException("행사를 만든 관리자는 스스로 승인할 수 없어요 (BN-08)");
                }
                if (approve && !admin.can(com.fashionshop.admin.AdminPermissions.PROMOTION_APPROVE)) {
                    throw new BusinessRuleException("행사 승인 권한이 있는 관리자만 승인할 수 있어요 (AD-68)");
                }
                if (approve && "DISCOUNT_TYPE.RATE".equals(type) && value > admin.limit(com.fashionshop.admin.AdminPermissions.PROMOTION_APPROVE).intValue()) {
                    throw new BusinessRuleException("할인율 " + value + "%는 내 역할의 승인 한도("
                            + admin.limit(com.fashionshop.admin.AdminPermissions.PROMOTION_APPROVE).intValue() + "%)를 넘어요 (AD-68)");
                }
                readyToConfirm(r, id, end, now);
                lockProducts(jdbc.sql("SELECT product_id FROM promotion_product WHERE promotion_id = ? AND status = 'PROMOTION_PRODUCT_STATUS.APPLIED'")
                        .param(id).query(Long.class).list());
                try {
                    jdbc.sql("""
                            UPDATE promotion SET status = 'PROMOTION_STATUS.CONFIRMED', approved_by_id = ?, approved_at = IF(? IS NULL, NULL, NOW(3)), updated_by = ?
                             WHERE promotion_id = ?""").params(approve ? admin.adminId() : null, approve ? admin.adminId() : null, by, id).update();
                } catch (DataAccessException e) {
                    if (String.valueOf(e.getMessage()).contains("[T20]")) throw new BusinessRuleException(overlapMessage(id, start, end));
                    throw e;
                }
            }
            case "CANCEL" -> {
                if ("PROMOTION_STATUS.CONFIRMED".equals(status) && !start.isAfter(now)) {
                    throw new BusinessRuleException("이미 시작한 행사는 취소 대신 [조기 종료]를 해요 (판매된 주문의 근거라서)");
                }
                if (!Set.of("PROMOTION_STATUS.DRAFT", "PROMOTION_STATUS.PENDING_APPROVAL", "PROMOTION_STATUS.CONFIRMED").contains(status)) {
                    throw new BusinessRuleException("이미 끝난 행사예요");
                }
                setStatus(id, "CANCELED", by);
            }
            case "END" -> {
                if (!"PROMOTION_STATUS.CONFIRMED".equals(status)) throw new BusinessRuleException("확정된 행사만 조기 종료해요");
                if (start.isAfter(now)) throw new BusinessRuleException("아직 시작 전이에요. [취소]를 해 주세요");
                if (!end.isAfter(now)) throw new BusinessRuleException("이미 기간이 끝난 행사예요");
                String reasonType = req.reasonType() == null ? "" : req.reasonType();
                if (!Set.of("MISTAKE", "QUALITY", "ETC").contains(reasonType)) throw new BusinessRuleException("조기 종료 사유(오입력·품질 문제·기타)를 골라 주세요");
                String reason = req.reason() == null ? "" : req.reason().strip();
                if (reason.isEmpty()) throw new BusinessRuleException("조기 종료 사유를 적어 주세요");
                jdbc.sql("""
                        UPDATE promotion SET status = 'PROMOTION_STATUS.EARLY_ENDED', end_at = GREATEST(NOW(3), start_at + INTERVAL 1 SECOND),
                               end_reason_type = ?, end_reason = ?, updated_by = ? WHERE promotion_id = ?""")
                        .params("PROMOTION_END_REASON_TYPE." + reasonType, reason.length() > 300 ? reason.substring(0, 300) : reason, by, id).update();
                if ("MISTAKE".equals(reasonType)) {
                    int[] result = orders.closeUnpaidForPromotion(id, "할인 행사 오입력으로 취소 (" + code + ")", by);
                    return new ActionResult("EARLY_ENDED", result[0], result[1]);
                }
            }
            default -> throw new BusinessRuleException("할 일을 골라 주세요");
        }
        return new ActionResult(AdminBenefitService.code(jdbc.sql("SELECT status FROM promotion WHERE promotion_id = ?").param(id).query(String.class).single()), 0, 0);
    }

    /** 확정·승인 요청 전 확인: 적용 대상 1개 이상, 끝 시각이 지나지 않음, 정액이면 모든 대상의 정가보다 작음 */
    private void readyToConfirm(Map<String, Object> r, long id, LocalDateTime end, LocalDateTime now) {
        List<Long> products = jdbc.sql("SELECT product_id FROM promotion_product WHERE promotion_id = ? AND status = 'PROMOTION_PRODUCT_STATUS.APPLIED'")
                .param(id).query(Long.class).list();
        List<String> problems = new ArrayList<>();
        if (products.isEmpty()) problems.add("대상 상품을 먼저 더해 주세요");
        if (!end.isAfter(now)) problems.add("끝 시각이 이미 지났어요. 기간을 고쳐 주세요");
        for (long p : products) {
            String why = amountProblem(r, p);
            if (why != null) problems.add(jdbc.sql("SELECT product_code FROM product WHERE product_id = ?").param(p).query(String.class).single() + ": " + why);
        }
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
    }

    /** 정액 할인이 정가 이상이면 판매가가 1원이 돼요 → 막아요 */
    private String amountProblem(Map<String, Object> r, long productId) {
        if (!"DISCOUNT_TYPE.AMOUNT".equals(r.get("discount_type"))) return null;
        Long list = jdbc.sql("""
                SELECT pp.list_price FROM product_price pp WHERE pp.product_id = ? AND pp.status = 'PRICE_STATUS.CONFIRMED' AND pp.start_at <= NOW(3)
                 ORDER BY pp.start_at DESC LIMIT 1""").param(productId).query(Long.class).optional().orElse(null);
        if (list == null) return "확정 가격 없음";
        return num(r, "discount_value") >= list ? String.format("정가 %,d원보다 할인 금액이 커요", list) : null;
    }

    private String overlapMessage(long id, LocalDateTime start, LocalDateTime end) {
        List<String> hits = jdbc.sql("""
                SELECT DISTINCT CONCAT(p.product_code, ' ↔ ', o.promotion_code) FROM promotion_product x
                  JOIN product p ON p.product_id = x.product_id
                  JOIN promotion_product y ON y.product_id = x.product_id AND y.promotion_id <> x.promotion_id AND y.status = 'PROMOTION_PRODUCT_STATUS.APPLIED'
                  JOIN promotion o ON o.promotion_id = y.promotion_id AND o.status = 'PROMOTION_STATUS.CONFIRMED' AND o.start_at < ? AND ? < o.end_at
                 WHERE x.promotion_id = ? AND x.status = 'PROMOTION_PRODUCT_STATUS.APPLIED' LIMIT 5""").params(end, start, id).query(String.class).list();
        return "같은 기간에 이미 확정된 할인 행사가 걸린 상품이 있어요 (상품당 행사 1개): " + String.join(", ", hits);
    }

    // ================================================================ 도우미

    private static final String SELECT_ROW = """
            SELECT pr.*, (SELECT COUNT(*) FROM promotion_product x WHERE x.promotion_id = pr.promotion_id AND x.status = 'PROMOTION_PRODUCT_STATUS.APPLIED') AS products,
                   (SELECT a.admin_name FROM admin a WHERE CONCAT('ADMIN:', a.admin_id) = pr.created_by) AS creator,
                   (SELECT a.admin_name FROM admin a WHERE a.admin_id = pr.approved_by_id) AS approver,
                   NOW(3) AS now_at
              FROM promotion pr""";

    private static PromotionRow row(Map<String, Object> r) {
        String status = (String) r.get("status");
        LocalDateTime start = ts(r.get("start_at"));
        LocalDateTime end = ts(r.get("end_at"));
        LocalDateTime now = ts(r.get("now_at"));
        String state = switch (status) {
            case "PROMOTION_STATUS.DRAFT" -> "작성 중";
            case "PROMOTION_STATUS.PENDING_APPROVAL" -> "승인 대기";
            case "PROMOTION_STATUS.EARLY_ENDED" -> "조기 종료";
            case "PROMOTION_STATUS.CANCELED" -> "취소";
            default -> start.isAfter(now) ? "예정" : end.isAfter(now) ? "진행 중" : "종료";
        };
        String type = (String) r.get("discount_type");
        long value = num(r, "discount_value");
        return new PromotionRow((String) r.get("promotion_code"), (String) r.get("promotion_name"),
                "PROMOTION_TARGET_CUSTOMER_TYPE.MEMBER".equals(r.get("target_customer_type")) ? "회원만" : "전체",
                "DISCOUNT_TYPE.RATE".equals(type) ? value + "%" : String.format("%,d원", value), start, end, AdminBenefitService.code(status), state,
                num(r, "products"), (String) r.get("creator"), (String) r.get("approver"), (String) r.get("display_text"));
    }

    private Map<String, Object> find(String code) {
        return jdbc.sql(SELECT_ROW + " WHERE pr.promotion_code = ?").param(code).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("할인 행사를 찾을 수 없어요"));
    }

    /** 같은 행사를 두 관리자가 동시에 바꾸지 않게 행 잠금 */
    private Map<String, Object> lock(String code) {
        return jdbc.sql("SELECT * FROM promotion WHERE promotion_code = ? FOR UPDATE").param(code).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new BusinessRuleException("할인 행사를 찾을 수 없어요"));
    }

    /** 두 행사를 동시에 확정해도 겹침 검사(T20)가 차례로 돌게 상품 행을 잠가요 (번호 순서로 잠가서 교착을 피해요) */
    private void lockProducts(List<Long> ids) {
        if (ids.isEmpty()) return;
        jdbc.sql("SELECT product_id FROM product WHERE product_id IN (:ids) ORDER BY product_id FOR UPDATE").param("ids", ids).query(Long.class).list();
    }

    private void setStatus(long id, String status, String by) {
        jdbc.sql("UPDATE promotion SET status = ?, updated_by = ? WHERE promotion_id = ?").params("PROMOTION_STATUS." + status, by, id).update();
    }

    private LocalDateTime now() {
        return jdbc.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
    }

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    private static LocalDateTime ts(Object v) {
        if (v == null) return null;
        if (v instanceof LocalDateTime t) return t;
        return ((java.sql.Timestamp) v).toLocalDateTime();
    }
}
