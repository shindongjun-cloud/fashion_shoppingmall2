package com.fashionshop.demo;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.LongConsumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.db.DbClock;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;

/**
 * 데모 고객: 2026-01-01 ~ 2026-12-31에 가입한 회원 N명을 쓰기 함수(CustomerAccountService)로만 넣어요.
 * 가입·배송지·소셜 연결·마케팅 동의/철회·정지/해제·탈퇴 신청/철회/완료를 "일어난 시각 순서"대로 실행하고,
 * 실행할 때마다 DB 시계를 그 시각으로 돌려서(DbClock) 기록 날짜가 자연스럽게 남아요.
 *
 * 가짜 데이터라는 표시: 이메일은 실제로 없는 example.com/net/org, 휴대폰은 010-0으로 시작하는 번호(검증 필요),
 * 주소는 실제 도로 이름 + 무작위 건물 번호. 같은 씨앗(42)이면 매번 같은 고객이 만들어져요.
 */
@Component
public class DemoCustomerSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoCustomerSeeder.class);
    private static final LocalDateTime START = LocalDateTime.of(2026, 1, 1, 0, 0);
    /** 운영 기록의 끝 = 지금 (2026-12-31을 넘지 않게). 미래 날짜 가입·탈퇴는 만들지 않아요 (2026-12-17 사용자 결정: 1월 1일부터 운영한 것처럼) */
    private static final LocalDateTime END = min(LocalDateTime.of(2026, 12, 31, 23, 59), LocalDateTime.now().minusMinutes(30));

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }
    /** 이미 넣었는지 확인하는 표시: 1번 데모 고객의 이메일 */
    static final String FIRST_EMAIL = "user0001@example.com";

    private final CustomerAccountService customers;
    private final DbClock clock;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;

    public DemoCustomerSeeder(CustomerAccountService customers, DbClock clock, TransactionTemplate tx, JdbcClient jdbc) {
        this.customers = customers;
        this.clock = clock;
        this.tx = tx;
        this.jdbc = jdbc;
    }

    /** 일어날 일 하나: 시각 + 누구(번호) + 할 일 */
    private record Event(LocalDateTime at, int person, int order, LongConsumer action) {
    }

    /**
     * @param count    고객 수
     * @param password 자체 로그인 고객의 비밀번호 (.env DEMO_CUSTOMER_PASSWORD)
     * @param adminId  정지·해제를 처리하는 관리자
     * @return 넣은 고객 수 (이미 있으면 0)
     */
    public int seed(int count, String password, long adminId) {
        if (count <= 0) return 0;
        boolean done = jdbc.sql("""
                SELECT COUNT(*) FROM customer_privacy WHERE customer_type = 'CUSTOMER_TYPE.MEMBER' AND email_hash = ?""")
                .param(customers.emailHash(FIRST_EMAIL)).query(Long.class).single() > 0;
        if (done) {
            log.info("[데모] 고객이 이미 있어서 건너뛰어요");
            return 0;
        }
        long started = System.currentTimeMillis();
        Random r = new Random(42);
        List<Event> events = new ArrayList<>();
        Map<Integer, Long> memberIds = new HashMap<>();
        Set<String> loginIds = new HashSet<>();
        List<LocalDateTime> signups = signupTimes(count, r);

        for (int i = 0; i < count; i++) {
            final int p = i;
            LocalDateTime at = signups.get(i);
            Person person = person(i, r, loginIds, at.toLocalDate());
            String pw = person.loginType == LoginType.OWN ? password : null;
            List<Event> mine = new ArrayList<>();

            // 가입 (코드 요청 → 2분 뒤 코드 입력)
            mine.add(new Event(at, p, 0, id -> {
                var code = customers.requestSignupCode(person.email);
                clock.travelTo(at.plusMinutes(2));
                long memberId = customers.completeSignup(code.verificationId(), code.code(), new SignupForm(
                        person.email, person.name, person.birth, person.phone, person.loginType, person.loginId, pw,
                        person.providerId, person.marketing, person.ip)).memberId();
                memberIds.put(p, memberId);
            }));
            // 배송지 1~3개: 첫 배송지는 가입 직후, 나머지는 몇 주 뒤
            int addresses = r.nextDouble() < 0.12 ? 0 : 1 + (r.nextDouble() < 0.3 ? 1 : 0) + (r.nextDouble() < 0.1 ? 1 : 0);
            for (int a = 0; a < addresses; a++) {
                LocalDateTime when = a == 0 ? at.plusMinutes(5 + r.nextInt(20)) : at.plusDays(7 + r.nextInt(120)).plusMinutes(r.nextInt(600));
                AddressForm form = DemoAddresses.address(r, person.name, person.phone, a);
                mine.add(new Event(when, p, 1, id -> customers.addAddress(id, form)));
            }
            // 소셜 로그인 추가 연결 (약 10%)
            if (r.nextDouble() < 0.10) {
                LoginType extra = person.loginType == LoginType.KAKAO ? LoginType.NAVER : LoginType.KAKAO;
                String provider = String.valueOf(1_000_000_000L + r.nextInt(900_000_000));
                mine.add(new Event(at.plusDays(3 + r.nextInt(90)), p, 2, id -> customers.linkSocialLogin(id, extra, provider)));
            }
            // 마케팅: 가입 때 안 했으면 나중에 동의(10%), 했으면 나중에 철회(15%)
            if (!person.marketing && r.nextDouble() < 0.10) {
                mine.add(new Event(at.plusDays(10 + r.nextInt(150)), p, 3, id -> customers.setMarketingConsent(id, true, person.ip)));
            } else if (person.marketing && r.nextDouble() < 0.15) {
                mine.add(new Event(at.plusDays(20 + r.nextInt(200)), p, 3, id -> customers.setMarketingConsent(id, false, person.ip)));
            }
            // 상태: 정지 약 2% (절반은 해제), 탈퇴 신청 약 5% (일부 철회, 나머지는 유예 7일 뒤 완료)
            double fate = r.nextDouble();
            if (fate < 0.02) {
                LocalDateTime susp = at.plusDays(15 + r.nextInt(120)).withHour(10 + r.nextInt(7));
                String reason = SUSPEND_REASONS[r.nextInt(SUSPEND_REASONS.length)];
                mine.add(new Event(susp, p, 4, id -> customers.suspend(adminId, id, reason)));
                if (r.nextBoolean()) {
                    mine.add(new Event(susp.plusDays(3 + r.nextInt(20)), p, 5,
                            id -> customers.releaseSuspension(adminId, id, "소명 확인 후 해제 (데모)")));
                }
            } else if (fate < 0.07) {
                LocalDateTime req = at.plusDays(20 + r.nextInt(200)).plusMinutes(r.nextInt(600));
                String[] reason = WITHDRAW_REASONS[r.nextInt(WITHDRAW_REASONS.length)];
                mine.add(new Event(req, p, 6, id -> customers.requestWithdrawal(id, reason[0], reason[1])));
                if (r.nextDouble() < 0.2) {
                    mine.add(new Event(req.plusDays(1 + r.nextInt(5)), p, 7, customers::cancelWithdrawal));
                } else {
                    // 유예 종료(7일) 다음 날 새벽 3시 작업이 완료해요
                    LocalDateTime job = req.plusDays(CustomerAccountService.GRACE_DAYS + 1).withHour(3).withMinute(0);
                    mine.add(new Event(job, p, 8, id -> customers.completeDueWithdrawals()));
                }
            }
            // 정지·탈퇴 신청 뒤에는 배송지 추가·연결·마케팅 변경을 하지 않아요 (정상 회원만 할 수 있어서)
            mine.stream().filter(e -> e.order() >= 4).map(Event::at).min(Comparator.naturalOrder())
                    .ifPresent(block -> mine.removeIf(e -> e.order() >= 1 && e.order() <= 3 && !e.at().isBefore(block)));
            events.addAll(mine);
        }

        // 지금(END)을 넘는 일은 버리고, 시각 순서대로 실행
        events.removeIf(e -> e.at().isAfter(END));
        events.sort(Comparator.comparing(Event::at).thenComparingInt(Event::person).thenComparingInt(Event::order));
        int n = 0;
        for (Event e : events) {
            tx.executeWithoutResult(s -> {
                clock.travelTo(e.at());
                e.action().accept(memberIds.getOrDefault(e.person(), -1L));
            });
            if (e.order() == 0 && ++n % 100 == 0) log.info("[데모] 고객 {} / {}", n, count);
        }
        log.info("[데모] 고객 {}명을 넣었어요 (일 {}건, {}초)", n, events.size(), (System.currentTimeMillis() - started) / 1000);
        return n;
    }

    // ------------------------------------------------------------------ 가입 시각

    /** 월별 가중치: 1월 오픈 이벤트로 가입이 몰리고, 그 뒤 쇼핑몰이 자라는 것처럼 조금씩 많게 + 11월(블랙프라이데이)·12월(연말) 조금 더 */
    private static final double[] MONTH_WEIGHT = {1.7, 0.8, 0.75, 0.75, 0.8, 0.85, 0.9, 0.95, 1.05, 1.15, 1.45, 1.4};
    /** 시간대 가중치 (0~23시): 점심·퇴근 후·밤에 많이 가입 */
    private static final int[] HOUR_WEIGHT = {3, 2, 1, 1, 1, 1, 2, 4, 6, 6, 6, 7, 9, 9, 7, 7, 7, 8, 9, 11, 12, 13, 12, 7};

    private static List<LocalDateTime> signupTimes(int count, Random r) {
        double total = 0;
        for (double w : MONTH_WEIGHT) total += w;
        int hourTotal = 0;
        for (int w : HOUR_WEIGHT) hourTotal += w;
        List<LocalDateTime> times = new ArrayList<>();
        LocalDateTime last = END.minusMinutes(3);   // 가입 2분 뒤 코드 입력까지 END 안에 들어가게
        while (times.size() < count) {
            double pick = r.nextDouble() * total;
            int month = 0;
            while (pick >= MONTH_WEIGHT[month]) pick -= MONTH_WEIGHT[month++];
            LocalDate first = LocalDate.of(2026, month + 1, 1);
            LocalDate day = first.plusDays(r.nextInt(first.lengthOfMonth()));
            int h = r.nextInt(hourTotal), hour = 0;
            while (h >= HOUR_WEIGHT[hour]) h -= HOUR_WEIGHT[hour++];
            LocalDateTime t = day.atTime(hour, r.nextInt(60), r.nextInt(60));
            if (!t.isAfter(last)) times.add(t);   // 아직 오지 않은 날은 다시 뽑아요 (마지막 날에 몰리지 않게)
        }
        times.sort(null);
        // 가입 직후 2분 뒤에 코드를 넣으니 마지막 날 23:57 이후는 당겨요
        times.replaceAll(t -> t.isAfter(END.minusMinutes(3)) ? END.minusMinutes(3) : t.isBefore(START) ? START : t);
        return times;
    }

    // ------------------------------------------------------------------ 사람

    private record Person(String name, String email, LocalDate birth, String phone, LoginType loginType,
                          String loginId, String providerId, boolean marketing, String ip) {
    }

    private static final String[] SURNAMES = {"김", "김", "김", "이", "이", "이", "박", "박", "최", "정", "강", "조", "윤", "장", "임",
            "한", "오", "서", "신", "권", "황", "안", "송", "전", "홍", "유", "고", "문", "양", "손", "배", "백", "허", "남궁"};
    private static final String[] MALE = {"민준", "서준", "도윤", "예준", "시우", "하준", "주원", "지호", "지훈", "준서", "준우", "현우",
            "도현", "건우", "우진", "선우", "서진", "민재", "현준", "연우", "유준", "정우", "승우", "승현", "시윤", "준혁", "은우", "지환",
            "승민", "지우", "유찬", "윤우", "민성", "준영", "시후", "진우", "지원", "수호", "재윤", "태윤", "성민", "동현", "상훈", "재현",
            "영호", "성호", "정훈", "용준", "태현", "민수", "경민", "준호"};
    private static final String[] FEMALE = {"서연", "서윤", "지우", "서현", "민서", "하은", "하윤", "윤서", "지민", "지유", "채원",
            "수아", "지아", "지윤", "은서", "다은", "예은", "수빈", "소율", "예린", "지현", "유진", "민지", "수진", "혜진"};
    private static final String[] ID_WORDS = {"style", "daily", "mono", "urban", "denim", "knit", "coat", "black", "navy", "minimal",
            "street", "cozy", "basic", "vintage", "classic", "outfit", "jacket", "boots", "wool", "linen", "city", "weekend",
            "simple", "dandy", "casual", "trend", "fit", "mood", "blue", "gray"};
    private static final String[] DOMAINS = {"example.com", "example.com", "example.net", "example.org"};

    private static Person person(int i, Random r, Set<String> loginIds, LocalDate signupDay) {
        boolean male = r.nextDouble() < 0.85;
        String name = SURNAMES[r.nextInt(SURNAMES.length)] + (male ? MALE[r.nextInt(MALE.length)] : FEMALE[r.nextInt(FEMALE.length)]);
        // 1번 고객 이메일은 "이미 넣었나" 표시로 써요 (FIRST_EMAIL)
        String email = i == 0 ? FIRST_EMAIL : String.format("user%04d@%s", i + 1, DOMAINS[r.nextInt(DOMAINS.length)]);
        // 나이: 가입 시점 만 19~59세 (20~30대 많게)
        double a = r.nextDouble();
        int age = a < 0.20 ? 19 + r.nextInt(6) : a < 0.62 ? 25 + r.nextInt(10) : a < 0.87 ? 35 + r.nextInt(10) : 45 + r.nextInt(15);
        LocalDate birth = signupDay.minusYears(age).minusDays(1 + r.nextInt(364));
        String phone = String.format("010-0%03d-%04d", r.nextInt(1000), r.nextInt(10000));
        double l = r.nextDouble();
        LoginType type = l < 0.55 ? LoginType.OWN : l < 0.80 ? LoginType.KAKAO : l < 0.95 ? LoginType.NAVER : LoginType.GOOGLE;
        String loginId = null;
        String providerId = null;
        if (type == LoginType.OWN) {
            do {
                String w = ID_WORDS[r.nextInt(ID_WORDS.length)];
                loginId = r.nextBoolean() ? w + (birth.getYear() % 100) + (r.nextInt(90) + 10)
                                          : w + ID_WORDS[r.nextInt(ID_WORDS.length)].substring(0, 3) + r.nextInt(1000);
                if (loginId.length() > 16) loginId = loginId.substring(0, 16);
            } while (!loginIds.add(loginId));
        } else {
            providerId = String.valueOf(1_000_000_000L + r.nextInt(900_000_000));
        }
        boolean marketing = r.nextDouble() < 0.40;
        String ip = String.format("%d.%d.*.*", 1 + r.nextInt(222), r.nextInt(256));
        return new Person(name, email, birth, phone, type, loginId, providerId, marketing, ip);
    }

    private static final String[] SUSPEND_REASONS = {
            "반복된 허위 반품 신청 의심 (데모)", "다른 사람 결제 수단 도용 의심 (데모)", "리뷰 도배·광고성 글 반복 (데모)"};
    private static final String[][] WITHDRAW_REASONS = {
            {"LOW_USE", null}, {"LOW_USE", null}, {"PRODUCT", null}, {"DELIVERY", null}, {"PRIVACY", null},
            {"ETC", "다른 쇼핑몰을 주로 써요 (데모)"}};
}
