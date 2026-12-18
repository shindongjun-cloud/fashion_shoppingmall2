package com.fashionshop.demo;

import java.util.List;

import com.fashionshop.purchase.PartnerService;

/**
 * 데모 거래처 3곳 (발주 상대). 분류(대분류 코드)별로 맡는 곳이 달라요.
 * 사업자등록번호는 앞 9자리 + 검증 숫자가 맞는 가짜 번호예요(실제 사업자 아님).
 */
final class DemoPartners {

    record Partner(String name, String businessNo, String phone, String email, List<String> tops) {
    }

    static final List<Partner> ALL = List.of(
            new Partner("한올니트 (니트·아우터 공장)", withCheck("214860137"), "031-555-0141", "order@hanol-knit.example", List.of("KNIT", "OUTER")),
            new Partner("모던봉제 (셔츠·상의·하의 공급사)", withCheck("105871024"), "02-555-0172", "po@modern-sewing.example",
                    List.of("SHIRT", "TOP", "BOTTOM", "SETUP")),
            new Partner("가죽공방 소호 (잡화·신발 공급사)", withCheck("312094458"), "02-555-0193", "sales@soho-leather.example", List.of("ACC", "SHOES")));

    private DemoPartners() {
    }

    static String withCheck(String nine) {
        for (int d = 0; d < 10; d++) if (PartnerService.validBusinessNo(nine + d)) return nine + d;
        throw new IllegalStateException("검증 숫자를 못 찾았어요: " + nine);
    }

    /** 대분류 코드 → 거래처 (없으면 첫 거래처) */
    static Partner forTop(String top) {
        return ALL.stream().filter(p -> p.tops().contains(top)).findFirst().orElse(ALL.get(0));
    }
}
