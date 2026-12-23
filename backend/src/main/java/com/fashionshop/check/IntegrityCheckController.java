package com.fashionshop.check;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;

/** 데이터 점검 결과 (관리자 대시보드 카드, 최고 관리자만) */
@RestController
public class IntegrityCheckController {

    private final IntegrityCheckService checks;

    IntegrityCheckController(IntegrityCheckService checks) {
        this.checks = checks;
    }

    @GetMapping("/api/admin/integrity")
    public IntegrityCheckService.Report latest(@AuthenticationPrincipal ActiveAdmin admin) {
        return checks.latest(admin);
    }

    @PostMapping("/api/admin/integrity/run")
    public IntegrityCheckService.Report run(@AuthenticationPrincipal ActiveAdmin admin) {
        return checks.runNow(admin);
    }
}
