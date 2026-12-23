package com.fashionshop.admin;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 관리자 권한 코드 (설계 10 표 4 "권한 기준"의 권한 코드, `대상.행위`).
 * 실제로 누가 무엇을 하는지는 DB의 역할 권한(admin_role_permission)이 정해요(AD-39). 요청마다 AdminSessionService가 읽어서 ActiveAdmin에 담아요.
 * DEFAULTS는 처음 넣은 값(V40·V41)과 같은 표예요. 테스트처럼 DB를 거치지 않고 ActiveAdmin을 만들 때만 써요
 * (AdminPermissionTest가 V40과 이 표가 같은지 확인해요)
 */
public final class AdminPermissions {

    private AdminPermissions() {
    }

    public static final String PRODUCT_VIEW = "product.view";
    public static final String PRODUCT_EDIT = "product.edit";
    public static final String INVENTORY_VIEW = "inventory.view";
    public static final String INVENTORY_EDIT = "inventory.edit";
    public static final String INVENTORY_ADJUST_APPROVE = "inventory.adjust_approve";
    public static final String INVENTORY_SETTING = "inventory.setting";
    public static final String PARTNER_VIEW = "partner.view";
    public static final String PARTNER_EDIT = "partner.edit";
    public static final String PURCHASE_ORDER = "purchase.order";
    public static final String PURCHASE_RECEIVE = "purchase.receive";
    public static final String ORDER_VIEW = "order.view";
    public static final String ORDER_SHIP = "order.ship";
    public static final String PAYMENT_CANCEL = "payment.cancel";
    public static final String CLAIM_HANDLE = "claim.handle";
    public static final String CLAIM_JUDGE = "claim.judge";
    public static final String BENEFIT_VIEW = "benefit.view";
    public static final String COUPON_EDIT = "coupon.edit";
    public static final String COUPON_ISSUE = "coupon.issue";
    public static final String POINT_GRANT = "point.grant";
    public static final String PROMOTION_EDIT = "promotion.edit";
    public static final String PROMOTION_APPROVE = "promotion.approve";
    public static final String REVIEW_MANAGE = "review.manage";
    public static final String CUSTOMER_VIEW = "customer.view";
    public static final String CUSTOMER_PRIVACY_VIEW = "customer.privacy_view";
    public static final String WITHDRAWAL_VIEW = "withdrawal.view";
    public static final String STATS_VIEW = "stats.view";
    public static final String AGENT_MANAGE = "agent.manage";
    public static final String REFUND_TRANSFER = "refund.transfer";
    public static final String REFUND_TRANSFER_APPROVE = "refund.transfer_approve";

    /** 권한 → 처음 부여한 역할 (V40과 같아요) */
    static final Map<String, List<String>> DEFAULT_ROLES = new LinkedHashMap<>();
    /** 승인 권한의 처음 한도 */
    static final Map<String, BigDecimal> DEFAULT_LIMITS = Map.of(POINT_GRANT, new BigDecimal("50000"),
            PROMOTION_APPROVE, new BigDecimal("100"), INVENTORY_ADJUST_APPROVE, new BigDecimal("100000"),
            REFUND_TRANSFER_APPROVE, new BigDecimal("1000000"));

    static {
        String all5 = "SUPER,PRODUCT_MD,CS,WAREHOUSE,MARKETING";
        put(PRODUCT_VIEW, all5);
        put(PRODUCT_EDIT, "SUPER,PRODUCT_MD");
        put(INVENTORY_VIEW, "SUPER,WAREHOUSE,PRODUCT_MD,CS");
        put(INVENTORY_EDIT, "SUPER,WAREHOUSE");
        put(INVENTORY_ADJUST_APPROVE, "SUPER,WAREHOUSE");
        put(INVENTORY_SETTING, "SUPER");
        put(PARTNER_VIEW, "SUPER,WAREHOUSE,PRODUCT_MD,CS,FINANCE");
        put(PARTNER_EDIT, "SUPER,PRODUCT_MD");
        put(PURCHASE_ORDER, "SUPER,PRODUCT_MD");
        put(PURCHASE_RECEIVE, "SUPER,WAREHOUSE");
        put(ORDER_VIEW, "SUPER,CS,WAREHOUSE");
        put(ORDER_SHIP, "SUPER,WAREHOUSE");
        put(PAYMENT_CANCEL, "SUPER,CS");
        put(CLAIM_HANDLE, "SUPER,CS,WAREHOUSE");
        put(CLAIM_JUDGE, "SUPER,CS");
        put(BENEFIT_VIEW, "SUPER,MARKETING,CS,FINANCE");
        put(COUPON_EDIT, "SUPER,MARKETING");
        put(COUPON_ISSUE, "SUPER,MARKETING,CS");
        put(POINT_GRANT, "SUPER,CS");
        put(PROMOTION_EDIT, "SUPER,MARKETING");
        put(PROMOTION_APPROVE, "SUPER,MARKETING");
        put(REVIEW_MANAGE, "SUPER,CS,MARKETING");
        put(CUSTOMER_VIEW, "SUPER,CS");
        put(CUSTOMER_PRIVACY_VIEW, "SUPER,CS");
        put(WITHDRAWAL_VIEW, "SUPER,CS");
        put(STATS_VIEW, "SUPER,FINANCE,MARKETING,PRODUCT_MD");
        put(AGENT_MANAGE, "SUPER");
        put(REFUND_TRANSFER, "SUPER,FINANCE");          // V41
        put(REFUND_TRANSFER_APPROVE, "SUPER,FINANCE");  // V41
    }

    private static void put(String code, String roles) {
        DEFAULT_ROLES.put(code, List.of(roles.split(",")));
    }

    /** 처음 값 기준으로 그 역할이 가진 권한 → 한도(한도 없는 권한은 0) */
    public static Map<String, BigDecimal> defaults(String roleCode) {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        DEFAULT_ROLES.forEach((code, roles) -> {
            if (roles.contains(roleCode)) m.put(code, DEFAULT_LIMITS.getOrDefault(code, BigDecimal.ZERO));
        });
        return Collections.unmodifiableMap(m);
    }
}
