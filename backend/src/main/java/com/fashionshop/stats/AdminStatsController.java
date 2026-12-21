package com.fashionshop.stats;

import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.stats.AdminStatsService.BuyerRow;
import com.fashionshop.stats.AdminStatsService.RankRow;
import com.fashionshop.stats.AdminStatsService.SalesRow;
import com.fashionshop.stats.AdminStatsService.Today;
import com.fashionshop.stats.AdminStatsService.WithdrawalRow;

/** 관리자 통계·탈퇴 회원 (읽기 전용) */
@RestController
public class AdminStatsController {

    private final AdminStatsService stats;

    public AdminStatsController(AdminStatsService stats) {
        this.stats = stats;
    }

    @GetMapping("/api/admin/stats/categories")
    public List<AdminStatsService.CategoryRow> categories(@AuthenticationPrincipal ActiveAdmin a,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "20") int limit) {
        return stats.categoryRank(a, from, to, limit);
    }

    @GetMapping("/api/admin/stats/claims")
    public List<AdminStatsService.ClaimRankRow> claims(@AuthenticationPrincipal ActiveAdmin a,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "QTY") String by, @RequestParam(defaultValue = "20") int limit) {
        return stats.claimRank(a, from, to, by, limit);
    }

    @GetMapping("/api/admin/stats/today")
    public Today today(@AuthenticationPrincipal ActiveAdmin a) {
        return stats.today(a);
    }

    /** 메인 대시보드: period = DAY(오늘) / MONTH(이번 달) / YEAR(올해 누적) */
    @GetMapping("/api/admin/stats/overview")
    public AdminStatsService.Overview overview(@AuthenticationPrincipal ActiveAdmin a, @RequestParam(defaultValue = "DAY") String period) {
        return stats.overview(a, period);
    }

    @GetMapping("/api/admin/stats/sales")
    public List<SalesRow> sales(@AuthenticationPrincipal ActiveAdmin a, @RequestParam(defaultValue = "DAY") String unit,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return stats.sales(a, unit, from, to);
    }

    @GetMapping("/api/admin/stats/products")
    public List<RankRow> products(@AuthenticationPrincipal ActiveAdmin a,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                  @RequestParam(required = false) Long categoryId, @RequestParam(defaultValue = "") String keyword,
                                  @RequestParam(defaultValue = "100") int limit) {
        return stats.productRank(a, from, to, categoryId, keyword, limit);
    }

    @GetMapping("/api/admin/stats/carts")
    public List<RankRow> carts(@AuthenticationPrincipal ActiveAdmin a, @RequestParam(defaultValue = "100") int limit) {
        return stats.cartRank(a, limit);
    }

    @GetMapping("/api/admin/stats/buyers")
    public List<BuyerRow> buyers(@AuthenticationPrincipal ActiveAdmin a,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                 @RequestParam(defaultValue = "100") int limit) {
        return stats.topBuyers(a, from, to, limit);
    }

    @GetMapping("/api/admin/withdrawals")
    public List<WithdrawalRow> withdrawals(@AuthenticationPrincipal ActiveAdmin a, @RequestParam(defaultValue = "ALL") String status,
                                           @RequestParam(defaultValue = "") String reasonType,
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return stats.withdrawals(a, status, reasonType, from, to);
    }
}
