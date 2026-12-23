package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fashionshop.master.MasterDataService;
import com.fashionshop.master.MasterDataService.BusinessInfo;
import com.fashionshop.master.MasterDataService.CodeForm;
import com.fashionshop.master.MasterDataService.FeeForm;
import com.fashionshop.master.MasterDataService.TermsForm;
import com.fashionshop.master.MasterDataService.ZoneForm;
import com.fashionshop.shop.ShopInfoController;

/** 기준 정보 관리(묶음 7): 최고 관리자만, 사유 필수(감사 로그), 확정·사용된 버전은 못 고침, 운영 코드만 수정 */
class MasterDataTest extends AdminOrderTestBase {

    @Autowired MasterDataService master;
    @Autowired ShopInfoController shop;

    long audits(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE target_table = ?", Long.class, "AUDIT_TARGET_TABLE." + table);
    }

    @Test
    void 약관은_작성_중에만_고치고_확정하면_시행_시작부터_쓰인다() {
        LocalDateTime later = LocalDateTime.now().plusDays(8).withNano(0);
        assertThatThrownBy(() -> master.saveTerms(cs, null, new TermsForm("SERVICE", "9.0", "이용약관", "본문", true, later, "개정")))
                .hasMessageContaining("최고 관리자");
        assertThatThrownBy(() -> master.saveTerms(superA, null, new TermsForm("SERVICE", "9.0", "이용약관", "본문", true, later, " ")))
                .hasMessageContaining("사유");
        assertThatThrownBy(() -> master.saveTerms(superA, null, new TermsForm("SERVICE", "0.9", "이용약관", "본문", true, later, "개정")))
                .hasMessageContaining("마지막 버전");
        assertThatThrownBy(() -> master.saveTerms(superA, null, new TermsForm("SERVICE", "2.0", "이용약관", "본문", true, LocalDateTime.now().minusDays(1), "개정")))
                .hasMessageContaining("소급");
        long before = audits("TERMS");
        long id = master.saveTerms(superA, null, new TermsForm("SERVICE", "2.0", "이용약관", "새 본문", true, later, "제3조 개정"));
        master.saveTerms(superA, id, new TermsForm(null, "2.0", "이용약관", "고친 본문", true, later, "오타 수정"));
        assertThat(master.termsDoc(superA, id).content()).isEqualTo("고친 본문");
        master.finalizeTerms(superA, id, "공지 후 확정");
        assertThat(master.termsDoc(superA, id).status()).isEqualTo("FINAL");
        assertThat(audits("TERMS") - before).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT change_reason FROM audit_log WHERE target_table = 'AUDIT_TARGET_TABLE.TERMS' ORDER BY audit_log_id DESC LIMIT 1",
                String.class)).isEqualTo("공지 후 확정");
        assertThatThrownBy(() -> master.saveTerms(superA, id, new TermsForm(null, "2.0", "이용약관", "또", true, later, "수정"))).hasMessageContaining("C-60");
        assertThatThrownBy(() -> master.deleteTermsDraft(superA, id, "삭제")).hasMessageContaining("C-60");
        // 시행 전이라 고객 화면은 아직 옛 버전
        assertThat(shop.terms("SERVICE").version()).isNotEqualTo("2.0");
        assertThat(master.terms(superA).stream().filter(t -> t.id() == id).findFirst().orElseThrow().current()).isFalse();
    }

    @Test
    void 공통_코드는_운영_코드만_바꾸고_허용_IP는_CIDR만_받는다() {
        assertThatThrownBy(() -> master.saveCode(superA, "ORDER_STATUS", new CodeForm("NEW", "새 상태", null, null, 99, null, "추가")))
                .hasMessageContaining("시스템 코드");
        master.saveCode(superA, "BANK", new CodeForm("test_bank", "테스트은행", "테스트은행", null, 990, null, "제휴 은행 추가"));
        assertThat(master.codes(superA, "BANK").stream().anyMatch(c -> c.value().equals("TEST_BANK") && c.status().equals("ACTIVE"))).isTrue();
        assertThatThrownBy(() -> master.saveCode(superA, "BANK", new CodeForm("TEST_BANK", "테스트은행", null, null, 990, "1", "값")))
                .hasMessageContaining("설정 값을 쓰지");
        master.setCodeStatus(superA, "BANK", "TEST_BANK", false, "제휴 종료");
        assertThat(master.codes(superA, "BANK").stream().filter(c -> c.value().equals("TEST_BANK")).findFirst().orElseThrow().status()).isEqualTo("DISABLED");
        assertThatThrownBy(() -> master.saveCode(superA, "ADMIN_ALLOWED_IP", new CodeForm("OFFICE2", "2층", null, null, 20, "10.0.0.300/24", "사무실")))
                .hasMessageContaining("CIDR");
        assertThatThrownBy(() -> master.saveCode(superA, "ADMIN_ALLOWED_IP", new CodeForm("OFFICE2", "2층", null, null, 20, "10.0.0.0/40", "사무실")))
                .hasMessageContaining("CIDR");
        master.saveCode(superA, "ADMIN_ALLOWED_IP", new CodeForm("OFFICE2", "2층", null, null, 20, "10.0.0.0/24", "사무실 2층"));
        assertThatThrownBy(() -> master.saveCode(superA, "INVENTORY_SETTING", new CodeForm("SAFETY_STOCK", "안전 재고", null, null, 10, "다섯", "변경")))
                .satisfiesAnyOf(e -> assertThat(e).hasMessageContaining("정수"), e -> assertThat(e).hasMessageContaining("시스템"));
    }

    @Test
    void 배송비_새_버전은_구역을_복사하고_사용한_뒤에는_못_고친다() {
        LocalDateTime at = LocalDateTime.now().plusDays(10).withNano(0);
        int zonesNow = master.feePolicies(superA).stream().filter(MasterDataService.FeePolicy::current).findFirst().orElseThrow().zones().size();
        master.saveFeePolicy(superA, null, new FeeForm(at, 3500L, 50000L, 3000L, 5000L, 3500L, 7000L, 7000L, 1, "택배 단가 인상"));
        var draft = master.feePolicies(superA).stream().filter(p -> p.startAt().equals(at)).findFirst().orElseThrow();
        assertThat(draft.status()).isEqualTo("DRAFT");
        assertThat(draft.zones()).hasSize(zonesNow);
        assertThatThrownBy(() -> master.addZone(superA, at, new ZoneForm("JEJU", "63000", "63100", "겹침", "추가"))).hasMessageContaining("겹쳐");
        assertThatThrownBy(() -> master.addZone(superA, at, new ZoneForm("REMOTE", "5", "6", "잘못", "추가"))).hasMessageContaining("DL-17");
        master.addZone(superA, at, new ZoneForm("REMOTE", "23100", "23116", "인천 옹진군", "도서 지역 추가"));
        master.saveFeePolicy(superA, at, new FeeForm(null, 3500L, 60000L, 3000L, 5000L, 3500L, 7000L, 7000L, 1, "무료 기준도 조정"));
        master.activateFeePolicy(superA, at, "공지 완료");
        var active = master.feePolicies(superA).stream().filter(p -> p.startAt().equals(at)).findFirst().orElseThrow();
        assertThat(active.status()).isEqualTo("ACTIVE");
        assertThat(active.freeThreshold()).isEqualTo(60000);
        assertThat(active.zones()).hasSize(zonesNow + 1);
        assertThat(active.current()).isFalse();   // 시작 전
        assertThat(shop.shopInfo().baseShippingFee()).isEqualTo(3000);   // 지금 주문은 옛 금액
        assertThatThrownBy(() -> master.addZone(superA, at, new ZoneForm("REMOTE", "24000", "24001", "x", "추가"))).hasMessageContaining("T12");
        assertThatThrownBy(() -> master.deleteFeeDraft(superA, at, "삭제")).hasMessageContaining("T12");
    }

    @Test
    void 사업자_정보와_달력() {
        LocalDateTime at = LocalDateTime.now().plusDays(3).withNano(0);
        BusinessInfo bad = new BusinessInfo(null, "슬로우 아카이브", "대표", "서울시", null, "02-000-0000", "help@example.com", "1234567890", "제2026-서울-0001호",
                null, null, null, null, null, null, at, null, false, "이전");
        assertThatThrownBy(() -> master.saveBusinessInfo(superA, null, bad)).hasMessageContaining("O-120");
        BusinessInfo good = new BusinessInfo(null, "슬로우 아카이브", "대표", "서울시 새 주소", null, "02-000-0000", "help@example.com", "123-45-67890",
                "제2026-서울-0001호", null, null, null, null, null, null, at, null, false, "사무실 이전");
        long id = master.saveBusinessInfo(superA, null, good);
        master.activateBusinessInfo(superA, id, "이전 공지");
        assertThatThrownBy(() -> master.saveBusinessInfo(superA, id, good)).hasMessageContaining("새 버전");

        int year = LocalDate.now().getYear() + 1;
        master.prepareYear(superA, year);
        LocalDate monday = LocalDate.of(year, 2, 1);
        while (monday.getDayOfWeek() != java.time.DayOfWeek.MONDAY) monday = monday.plusDays(1);
        LocalDate d = monday;
        int seqNext = master.calendarMonth(superA, year, 2).days().stream().filter(x -> x.date().equals(d.plusDays(1))).findFirst().orElseThrow().seq();
        master.setDay(superA, d, "PUBLIC", "설날", "정부 발표", true);
        var feb = master.calendarMonth(superA, year, 2).days();
        assertThat(feb.stream().filter(x -> x.date().equals(d)).findFirst().orElseThrow().legalBusinessDay()).isFalse();
        assertThat(feb.stream().filter(x -> x.date().equals(d.plusDays(1))).findFirst().orElseThrow().seq()).isEqualTo(seqNext - 1);
        assertThatThrownBy(() -> master.setDay(superA, d.plusDays(5), "COMPANY", "휴무", "x", false)).hasMessageContaining("주말");
        assertThat(master.confirmYear(superA, year, "정부 발표 반영 끝")).isGreaterThan(0);
        assertThat(master.calendarMonth(superA, year, 2).plannedInYear()).isZero();
    }
}
