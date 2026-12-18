package com.fashionshop.shop;

import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;


/**
 * 사이트 하단·약관 화면용 공개 정보 (로그인 없이). 2026-12-17
 * - 사업자 정보: 지금 사용 중인 버전 (전자상거래법상 사이트에 표시하는 정보, 검증 필요)
 * - 배송·반품 비용: 지금 사용 중인 배송비 정책 (이용안내 화면)
 * - 약관: 고객이 보는 약관의 지금 버전만 (관리자 보안 서약 등은 안 보여요)
 */
@RestController
public class ShopInfoController {

    /** 공개하는 약관 종류 */
    private static final Set<String> PUBLIC_TERMS = Set.of("SERVICE", "PRIVACY", "PURCHASE", "MARKETING", "GUEST_PRIVACY");

    private final JdbcClient jdbc;

    public ShopInfoController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ShopInfo(String companyName, String representativeName, String businessAddress, String complaintAddress, String mainPhone,
                           String mainEmail, String businessNo, String mailOrderReportNo, String hostingProviderName, String privacyOfficerName,
                           String privacyOfficerContact, long baseShippingFee, long freeShippingThreshold, long jejuSurcharge, long remoteSurcharge,
                           long returnOneWayFee, long exchangeRoundTripFee) {
    }

    @GetMapping("/api/shop-info")
    public ShopInfo shopInfo() {
        Map<String, Object> b = jdbc.sql("""
                SELECT company_name, representative_name, business_address, complaint_address, main_phone, main_email, business_no,
                       mail_order_report_no, hosting_provider_name, privacy_officer_name, privacy_officer_contact
                  FROM shop_business_info WHERE status = 'VERSION_STATUS.ACTIVE' AND start_at <= NOW(3) ORDER BY start_at DESC LIMIT 1""")
                .query().singleRow();
        Map<String, Object> s = jdbc.sql("""
                SELECT base_shipping_fee, free_shipping_threshold_amount, jeju_surcharge_fee, remote_surcharge_fee, return_one_way_fee, exchange_round_trip_fee
                  FROM shipping_fee_policy WHERE status = 'VERSION_STATUS.ACTIVE' AND start_at <= NOW(3) ORDER BY start_at DESC LIMIT 1""")
                .query().singleRow();
        return new ShopInfo(str(b, "company_name"), str(b, "representative_name"), str(b, "business_address"), str(b, "complaint_address"),
                str(b, "main_phone"), str(b, "main_email"), str(b, "business_no"), str(b, "mail_order_report_no"), str(b, "hosting_provider_name"),
                str(b, "privacy_officer_name"), str(b, "privacy_officer_contact"), num(s, "base_shipping_fee"), num(s, "free_shipping_threshold_amount"),
                num(s, "jeju_surcharge_fee"), num(s, "remote_surcharge_fee"), num(s, "return_one_way_fee"), num(s, "exchange_round_trip_fee"));
    }

    public record TermsDoc(String type, String version, String title, String content, String startAt) {
    }

    @GetMapping("/api/terms/view/{type}")
    public TermsDoc terms(@PathVariable String type) {
        if (!PUBLIC_TERMS.contains(type)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "약관을 찾을 수 없어요");
        return jdbc.sql("""
                SELECT terms_version, terms_title, terms_content, DATE_FORMAT(start_at, '%Y-%m-%d') FROM terms
                 WHERE terms_type = ? AND status = 'TERMS_STATUS.FINAL' AND start_at <= NOW(3) ORDER BY start_at DESC LIMIT 1""")
                .param("TERMS_TYPE." + type)
                .query((rs, i) -> new TermsDoc(type, rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "약관을 찾을 수 없어요"));
    }

    private static String str(Map<String, Object> m, String k) {
        return (String) m.get(k);
    }

    private static long num(Map<String, Object> m, String k) {
        return ((Number) m.get(k)).longValue();
    }
}
