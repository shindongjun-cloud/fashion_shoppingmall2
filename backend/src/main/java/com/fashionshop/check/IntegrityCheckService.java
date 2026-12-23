package com.fashionshop.check;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;

/**
 * 정기 점검 실행 (목록은 IntegrityChecks). 매일 새벽 IntegrityCheckJobs가 돌리고, 최고 관리자가 대시보드에서 바로 다시 돌릴 수도 있어요.
 * 결과는 메모리에만 둬요(설계에 점검 결과 테이블이 없어요. 서버를 다시 켜면 처음 볼 때 새로 돌려요).
 * 점검 하나가 실패해도(쿼리 오류) 나머지는 계속 돌리고, 실패한 점검은 "오류"로 보여 줘요
 */
@Service
public class IntegrityCheckService {

    static final Logger log = LoggerFactory.getLogger(IntegrityCheckService.class);
    static final int SAMPLES = 5;

    private final JdbcClient jdbc;
    private final AtomicReference<Report> last = new AtomicReference<>();

    public IntegrityCheckService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** count = 어긋난 행 수, samples = 앞 5개(번호만), error = 쿼리가 실패했으면 이유 */
    public record Item(String id, String area, String title, long count, List<String> samples, String error) {
    }

    public record Report(LocalDateTime checkedAt, int total, int problems, int errors, List<Item> items) {
    }

    public Report run() {
        List<Item> items = new ArrayList<>();
        for (IntegrityChecks.Check c : IntegrityChecks.ALL) {
            try {
                long n = jdbc.sql("SELECT COUNT(*) FROM (\n" + c.sql() + "\n) x").query(Long.class).single();
                List<String> s = n == 0 ? List.of()
                        : jdbc.sql("SELECT ref FROM (\n" + c.sql() + "\n) y LIMIT " + SAMPLES).query(String.class).list();
                items.add(new Item(c.id(), c.area(), c.title(), n, s, null));
            } catch (RuntimeException e) {
                log.error("점검 {} 실패: {}", c.id(), e.getMessage());
                items.add(new Item(c.id(), c.area(), c.title(), 0, List.of(), "점검 쿼리가 실패했어요"));
            }
        }
        LocalDateTime at = jdbc.sql("SELECT NOW()").query(LocalDateTime.class).single();
        Report r = new Report(at, items.size(), (int) items.stream().filter(i -> i.count() > 0).count(),
                (int) items.stream().filter(i -> i.error() != null).count(), items);
        last.set(r);
        return r;
    }

    /** 대시보드: 마지막 결과(없으면 지금 돌려요). 최고 관리자만 */
    public Report latest(ActiveAdmin admin) {
        requireSuper(admin);
        Report r = last.get();
        return r != null ? r : run();
    }

    public Report runNow(ActiveAdmin admin) {
        requireSuper(admin);
        return run();
    }

    private static void requireSuper(ActiveAdmin admin) {
        if (!admin.superAdmin()) throw new BusinessRuleException("데이터 점검은 최고 관리자만 볼 수 있어요");
    }
}
