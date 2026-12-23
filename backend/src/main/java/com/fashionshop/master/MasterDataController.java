package com.fashionshop.master;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;

/** 기준 정보 관리 API (최고 관리자). 배송비 정책은 시작 일시가 키라 ?at=2027-01-01T00:00:00 으로 가리켜요 */
@RestController
public class MasterDataController {

    private final MasterDataService master;

    public MasterDataController(MasterDataService master) {
        this.master = master;
    }

    public record Reason(String reason) {
    }

    private static Map<String, Object> ok(String message) {
        return Map.of("message", message);
    }

    // ---------------------------------------------------------------- 달력

    @GetMapping("/api/admin/master/calendar")
    public MasterDataService.CalendarMonth calendar(@AuthenticationPrincipal ActiveAdmin admin, @RequestParam int year, @RequestParam int month) {
        return master.calendarMonth(admin, year, month);
    }

    public record DayForm(String type, String name, String reason, boolean confirmed) {
    }

    @PostMapping("/api/admin/master/calendar/{date}")
    public Map<String, Object> setDay(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                      @RequestBody DayForm f) {
        master.setDay(admin, date, f.type(), f.name(), f.reason(), f.confirmed());
        return ok(date + " 달력을 바꿨어요. 이미 정해진 환불·출고 기한은 그대로예요");
    }

    @PostMapping("/api/admin/master/calendar/years/{year}/confirm")
    public Map<String, Object> confirmYear(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable int year, @RequestBody Reason f) {
        return ok(year + "년 " + master.confirmYear(admin, year, f.reason()) + "일을 확정했어요");
    }

    @PostMapping("/api/admin/master/calendar/years/{year}/prepare")
    public Map<String, Object> prepareYear(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable int year) {
        return ok(year + "년 달력 " + master.prepareYear(admin, year) + "일을 만들었어요 (설·추석 등은 직접 넣어요)");
    }

    // ---------------------------------------------------------------- 공통 코드

    @GetMapping("/api/admin/master/code-groups")
    public List<MasterDataService.CodeGroup> groups(@AuthenticationPrincipal ActiveAdmin admin) {
        return master.codeGroups(admin);
    }

    @GetMapping("/api/admin/master/code-groups/{group}/codes")
    public List<MasterDataService.Code> codes(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String group) {
        return master.codes(admin, group);
    }

    @PostMapping("/api/admin/master/code-groups/{group}/codes")
    public Map<String, Object> saveCode(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String group, @RequestBody MasterDataService.CodeForm f) {
        master.saveCode(admin, group, f);
        return ok("저장했어요");
    }

    public record StatusForm(boolean active, String reason) {
    }

    @PostMapping("/api/admin/master/code-groups/{group}/codes/{value}/status")
    public Map<String, Object> codeStatus(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String group, @PathVariable String value,
                                          @RequestBody StatusForm f) {
        master.setCodeStatus(admin, group, value, f.active(), f.reason());
        return ok(f.active() ? "다시 쓰게 했어요" : "사용을 멈췄어요. 지난 데이터는 그대로예요");
    }

    // ---------------------------------------------------------------- 약관

    @GetMapping("/api/admin/master/terms")
    public List<MasterDataService.TermsRow> terms(@AuthenticationPrincipal ActiveAdmin admin) {
        return master.terms(admin);
    }

    @GetMapping("/api/admin/master/terms/{id}")
    public MasterDataService.TermsDoc termsDoc(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id) {
        return master.termsDoc(admin, id);
    }

    @PostMapping("/api/admin/master/terms")
    public Map<String, Object> newTerms(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody MasterDataService.TermsForm f) {
        return Map.of("id", master.saveTerms(admin, null, f), "message", "새 버전을 작성 중으로 저장했어요");
    }

    @PostMapping("/api/admin/master/terms/{id}")
    public Map<String, Object> editTerms(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody MasterDataService.TermsForm f) {
        return Map.of("id", master.saveTerms(admin, id, f), "message", "저장했어요");
    }

    @PostMapping("/api/admin/master/terms/{id}/finalize")
    public Map<String, Object> finalizeTerms(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody Reason f) {
        master.finalizeTerms(admin, id, f.reason());
        return ok("확정했어요. 시행 시작부터 고객 화면에 쓰여요");
    }

    @PostMapping("/api/admin/master/terms/{id}/delete")
    public Map<String, Object> deleteTerms(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody Reason f) {
        master.deleteTermsDraft(admin, id, f.reason());
        return ok("작성 중 버전을 지웠어요");
    }

    // ---------------------------------------------------------------- 사업자 정보

    @GetMapping("/api/admin/master/business-info")
    public List<MasterDataService.BusinessInfo> businessInfos(@AuthenticationPrincipal ActiveAdmin admin) {
        return master.businessInfos(admin);
    }

    @PostMapping("/api/admin/master/business-info")
    public Map<String, Object> newBusiness(@AuthenticationPrincipal ActiveAdmin admin, @RequestBody MasterDataService.BusinessInfo f) {
        return Map.of("id", master.saveBusinessInfo(admin, null, f), "message", "새 버전을 작성 중으로 저장했어요");
    }

    @PostMapping("/api/admin/master/business-info/{id}")
    public Map<String, Object> editBusiness(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody MasterDataService.BusinessInfo f) {
        return Map.of("id", master.saveBusinessInfo(admin, id, f), "message", "저장했어요");
    }

    @PostMapping("/api/admin/master/business-info/{id}/activate")
    public Map<String, Object> activateBusiness(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody Reason f) {
        master.activateBusinessInfo(admin, id, f.reason());
        return ok("사용으로 바꿨어요. 시작 일시부터 사이트 하단·새 주문에 쓰여요");
    }

    @PostMapping("/api/admin/master/business-info/{id}/delete")
    public Map<String, Object> deleteBusiness(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long id, @RequestBody Reason f) {
        master.deleteBusinessDraft(admin, id, f.reason());
        return ok("작성 중 버전을 지웠어요");
    }

    // ---------------------------------------------------------------- 배송비 정책·구역

    @GetMapping("/api/admin/master/shipping-fees")
    public List<MasterDataService.FeePolicy> fees(@AuthenticationPrincipal ActiveAdmin admin) {
        return master.feePolicies(admin);
    }

    @PostMapping("/api/admin/master/shipping-fees")
    public Map<String, Object> saveFee(@AuthenticationPrincipal ActiveAdmin admin,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at,
                                       @RequestBody MasterDataService.FeeForm f) {
        master.saveFeePolicy(admin, at, f);
        return ok(at == null ? "새 버전을 작성 중으로 만들고 지금 배송 구역을 복사했어요" : "저장했어요");
    }

    @PostMapping("/api/admin/master/shipping-fees/zones")
    public Map<String, Object> addZone(@AuthenticationPrincipal ActiveAdmin admin,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at,
                                       @RequestBody MasterDataService.ZoneForm f) {
        master.addZone(admin, at, f);
        return ok("구역을 넣었어요");
    }

    @PostMapping("/api/admin/master/shipping-fees/zones/{seq}/delete")
    public Map<String, Object> deleteZone(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable int seq,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at, @RequestBody Reason f) {
        master.deleteZone(admin, at, seq, f.reason());
        return ok("구역을 뺐어요");
    }

    @PostMapping("/api/admin/master/shipping-fees/activate")
    public Map<String, Object> activateFee(@AuthenticationPrincipal ActiveAdmin admin,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at, @RequestBody Reason f) {
        master.activateFeePolicy(admin, at, f.reason());
        return ok("사용으로 바꿨어요. 시작 일시 뒤 새 주문부터 이 금액이에요");
    }

    @PostMapping("/api/admin/master/shipping-fees/delete")
    public Map<String, Object> deleteFee(@AuthenticationPrincipal ActiveAdmin admin,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at, @RequestBody Reason f) {
        master.deleteFeeDraft(admin, at, f.reason());
        return ok("작성 중 버전을 지웠어요");
    }
}
