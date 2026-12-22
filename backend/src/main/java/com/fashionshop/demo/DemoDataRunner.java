package com.fashionshop.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.payment.TossClient;

/**
 * 포트폴리오용 데모 데이터. "demo" 프로필로 켤 때만 돌아요:
 *   ./gradlew bootRun --args='--spring.profiles.active=demo'
 * 이미 데이터가 있으면 건너뛰어요(여러 번 켜도 늘지 않음). 모든 데이터는 쓰기 함수(서비스)를 거쳐 넣어요.
 * 기능을 만들 때마다 여기에 단계를 더해요 (상품 → 고객 500명 → 주문·결제·배송 → 환불·리뷰).
 */
@Component
@Profile("demo")
public class DemoDataRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataRunner.class);

    private final AdminAccountService admins;
    private final String demoAdminPassword;
    private final DemoProductSeeder productSeeder;
    private final JdbcClient jdbc;
    private final Resource productsFile;
    private final DemoCustomerSeeder customerSeeder;
    private final int customerCount;
    private final String demoCustomerPassword;
    private final PasswordEncoder passwordEncoder;
    // 데모 할인 행사 (setter 주입: 테스트가 만드는 DemoDataRunner는 기본값 false라 행사를 넣지 않아요)
    private boolean demoPromotions;
    private org.springframework.transaction.support.TransactionTemplate tx;
    private com.fashionshop.common.db.DbSession dbSession;

    private DemoReviewSeeder reviewSeeder;   // setter 주입: 테스트가 만드는 DemoDataRunner는 null이라 리뷰를 넣지 않아요

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void reviews(DemoReviewSeeder reviewSeeder) {
        this.reviewSeeder = reviewSeeder;
    }

    private boolean demoReviews;

    // 1년 운영 기록 (setter 주입: 테스트가 만드는 DemoDataRunner는 null이라 넣지 않아요)
    private DemoHistorySeeder historySeeder;
    private boolean demoHistory;
    /** 빈 날 채우기 (기록 뒤로 날짜가 지났을 때). 끄려면 shop.demo.history-catch-up=false */
    private boolean catchUp;
    private long catchUpMinutes;
    private com.fashionshop.common.db.DbClock clock;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void history(DemoHistorySeeder historySeeder, @Value("${shop.demo.history:false}") boolean enabled, com.fashionshop.common.db.DbClock clock,
                 @Value("${shop.demo.history-catch-up:true}") boolean catchUp, @Value("${shop.demo.history-catch-up-minutes:180}") long catchUpMinutes) {
        this.historySeeder = historySeeder;
        this.demoHistory = enabled;
        this.catchUp = catchUp;
        this.catchUpMinutes = catchUpMinutes;
        this.clock = clock;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void reviewsEnabled(@Value("${shop.demo.reviews:false}") boolean enabled, @Value("${shop.demo.reviews-rewrite:false}") boolean rewrite) {
        this.demoReviews = enabled;
        this.rewriteReviews = rewrite;
    }

    private boolean rewriteReviews;   // 켤 때 --shop.demo.reviews-rewrite=true 를 주면 데모 리뷰 문장만 다시 써요

    @org.springframework.beans.factory.annotation.Autowired
    void promotions(@Value("${shop.demo.promotions:false}") boolean enabled, org.springframework.transaction.support.TransactionTemplate tx,
                    com.fashionshop.common.db.DbSession dbSession) {
        this.demoPromotions = enabled;
        this.tx = tx;
        this.dbSession = dbSession;
    }

    public DemoDataRunner(AdminAccountService admins, @Value("${shop.demo.admin-password:}") String demoAdminPassword,
                          DemoProductSeeder productSeeder, JdbcClient jdbc,
                          @Value("${shop.demo.products-file:classpath:demo/products.json}") Resource productsFile,
                          DemoCustomerSeeder customerSeeder, @Value("${shop.demo.customer-count:500}") int customerCount,
                          @Value("${shop.demo.customer-password:}") String demoCustomerPassword, PasswordEncoder passwordEncoder) {
        this.passwordEncoder = passwordEncoder;
        this.productsFile = productsFile;
        this.customerSeeder = customerSeeder;
        this.customerCount = customerCount;
        this.demoCustomerPassword = demoCustomerPassword;
        this.productSeeder = productSeeder;
        this.jdbc = jdbc;
        this.admins = admins;
        this.demoAdminPassword = TossClient.unquote(demoAdminPassword);   // .env 따옴표는 값이 아니에요
    }

    @Override
    public void run(ApplicationArguments args) {
        seedAdmins();
        seedProducts();
        seedSignupCoupon();   // 고객보다 먼저: 1월 1일부터 가입하면 쿠폰을 받게
        seedCustomers();
        seedPromotions();
        seedPartners();
        touchUpDemoData();
        seedHistory();        // 1년 운영 기록 (리뷰 포함)
        seedReviews();        // 리뷰가 하나도 없을 때만
        seedAgentRequests();  // AI 에이전트 요청 기록이 하나도 없을 때만 (장바구니 기록에 맞춰)
        prepareAdminFirstLogin();
    }

    /**
     * 데모 관리자1을 "첫 로그인 대기"로: 관리자2가 임시 비밀번호(= .env의 DEMO_ADMIN_PASSWORD)를 발급해요.
     * 사용자가 /admin/login 에서 들어와 새 비밀번호 + 자기 휴대폰 OTP 앱 등록 + 보안 서약을 하면 "사용"이 돼요.
     * 한 번도 로그인하지 않았을 때만. 임시 비밀번호 24시간이 지났거나, .env 값이 바뀌어 지금 값과 다르면 켤 때 다시 발급해요.
     */
    private void prepareAdminFirstLogin() {
        if (demoAdminPassword.isBlank()) {
            log.info("[데모] DEMO_ADMIN_PASSWORD가 비어 있어서 admin1 임시 비밀번호를 만들지 않아요");
            return;
        }
        if (admins.codeLogin()) {
            // 데모 인증번호 로그인: 첫 설정(비밀번호 변경·OTP 등록·서약) 없이 admin1을 바로 "사용"으로 (한 번도 로그인 안 했을 때만)
            var a1 = jdbc.sql("SELECT admin_id FROM admin WHERE login_email = 'admin1@example.com'").query(Long.class).optional();
            var a2 = jdbc.sql("SELECT admin_id FROM admin WHERE login_email = 'admin2@example.com'").query(Long.class).optional();
            if (a1.isPresent() && a2.isPresent() && admins.activateDemoAdmin(a2.get(), a1.get(), demoAdminPassword)) {
                log.info("[데모] admin1@example.com 바로 사용 (비밀번호 = .env의 DEMO_ADMIN_PASSWORD, 로그인 때 화면에 인증번호가 보여요)");
            }
            return;
        }
        var row = jdbc.sql("""
                SELECT admin_id, status, password_hash, temp_password_expires_at > NOW(3) AS alive FROM admin
                 WHERE login_email = 'admin1@example.com' AND last_login_at IS NULL""").query().listOfRows();
        if (row.isEmpty()) {
            log.info("[데모] admin1은 이미 로그인한 적이 있어서 임시 비밀번호를 만들지 않아요");
            return;
        }
        boolean alive = row.get(0).get("alive") != null && ((Number) row.get(0).get("alive")).intValue() == 1;
        String hash = (String) row.get(0).get("password_hash");
        boolean same = hash != null && passwordEncoder.matches(demoAdminPassword, hash);
        if ("ADMIN_STATUS.REGISTERED".equals(row.get(0).get("status")) && alive && same) {
            log.info("[데모] admin1 임시 비밀번호가 .env 값과 같고 아직 살아 있어서 그대로 둬요");
            return;
        }
        long admin1 = ((Number) row.get(0).get("admin_id")).longValue();
        long admin2 = jdbc.sql("SELECT admin_id FROM admin WHERE login_email = 'admin2@example.com'").query(Long.class).single();
        admins.reissueTempPassword(admin2, admin1, demoAdminPassword, "데모: 첫 로그인 설정 체험용 임시 비밀번호");
        log.info("[데모] admin1@example.com 첫 로그인 대기 (임시 비밀번호 = .env의 DEMO_ADMIN_PASSWORD, 24시간)");
    }

    /** 회원 (2026-01-01 ~ 12-31 가입). 정지·해제는 관리자2가 처리 */
    private void seedCustomers() {
        if (customerCount <= 0) return;
        if (demoCustomerPassword.isBlank()) {
            throw new IllegalStateException(".env에 DEMO_CUSTOMER_PASSWORD가 없어요");
        }
        var staff = jdbc.sql("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' ORDER BY admin_id LIMIT 2")
                .query(Long.class).list();
        customerSeeder.seed(customerCount, demoCustomerPassword, staff.get(1));
    }

    /** 남성복 상품 (products.json, Unsplash 실사진). 작성 = 관리자1, 가격 확정 = 관리자2 */
    private void seedProducts() {
        var staff = jdbc.sql("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' ORDER BY admin_id LIMIT 2")
                .query(Long.class).list();
        productSeeder.seed(productsFile, staff.get(0), staff.get(1));
    }

    /**
     * 이미 만든 데모 DB를 지금 데모 파일에 맞춰요 (2026-12-17, 여러 번 켜도 같은 결과):
     * 하위 분류 이름 = products.json(영어), 상품정보제공고시 제조국 = 대한민국. 새로 만드는 DB는 처음부터 이 값이라 바뀌는 게 없어요.
     */
    private void touchUpDemoData() {
        if (tx == null || !productsFile.exists()) return;
        var root = tools.jackson.databind.json.JsonMapper.builder().build().readTree(readAll(productsFile));
        java.util.Map<String, String> names = new java.util.LinkedHashMap<>();
        for (var top : root.get("categories")) {
            names.put(top.get("code").asString(), top.get("name").asString());
            for (var leaf : top.get("children")) names.put(leaf.get("code").asString(), leaf.get("name").asString());
        }
        java.util.Map<String, String> colors = new java.util.LinkedHashMap<>();
        for (var c : root.get("colors")) colors.put(c.get("code").asString(), c.get("name").asString());
        var system = jdbc.sql("SELECT admin_id FROM admin WHERE system_job_code = 'SYSTEM'").query(Long.class).optional();
        if (system.isEmpty()) return;
        int[] changed = new int[3];
        tx.executeWithoutResult(st -> {
            dbSession.set(com.fashionshop.common.db.DbSession.ADMIN_ID, system.get());
            dbSession.set(com.fashionshop.common.db.DbSession.AUDIT_REASON, "데모 데이터 정리: 분류 이름 영어, 제조국 대한민국");
            String by = "ADMIN:" + system.get();
            for (var e : names.entrySet()) {
                changed[0] += jdbc.sql("UPDATE category SET category_name = ?, updated_by = ? WHERE category_code = ? AND category_name <> ?")
                        .params(e.getValue(), by, e.getKey(), e.getValue()).update();
            }
            changed[1] = jdbc.sql("UPDATE product_info_notice SET notice_value = '대한민국', updated_by = ? WHERE notice_value IN ('중국', '베트남')")
                    .param(by).update();
            // 컬러 이름 (2026-12-17 영어로): 바뀐 컬러만 [예전 이름 → 새 이름]. 긴 이름부터 바꿔요("라이트그레이" 안의 "그레이"가 먼저 바뀌지 않게)
            java.util.List<String[]> renames = new java.util.ArrayList<>();
            for (var e : colors.entrySet()) {
                jdbc.sql("SELECT color_name FROM color WHERE color_code = ?").param(e.getKey()).query(String.class).optional()
                        .filter(old -> !old.equals(e.getValue())).ifPresent(old -> renames.add(new String[] { old, e.getValue() }));
            }
            renames.sort((x, y) -> y[0].length() - x[0].length());
            for (String[] rn : renames) {
                jdbc.sql("UPDATE color SET color_name = ?, updated_by = ? WHERE color_name = ?").params(rn[1], by, rn[0]).update();
                // 상품정보제공고시 "색상" 칸 (의류 2, 신발 11, 가방 20번 항목)
                jdbc.sql("""
                        UPDATE product_info_notice n JOIN product_info_notice_item i
                               ON i.notice_category_code = n.notice_category_code AND i.notice_item_id = n.notice_item_id
                           SET n.notice_value = REPLACE(n.notice_value, ?, ?), n.updated_by = ?
                         WHERE i.notice_item_name = '색상' AND n.notice_value LIKE CONCAT('%', ?, '%')""").params(rn[0], rn[1], by, rn[0]).update();
                // 상품 설명 첫 문장 "<컬러> 컬러로 나온 …"의 컬러 부분만
                jdbc.sql("""
                        UPDATE product SET product_description = CONCAT(REPLACE(SUBSTRING_INDEX(product_description, ' 컬러로 나온 ', 1), ?, ?),
                               SUBSTRING(product_description, LOCATE(' 컬러로 나온 ', product_description))), updated_by = ?
                         WHERE LOCATE(' 컬러로 나온 ', product_description) > 0
                           AND SUBSTRING_INDEX(product_description, ' 컬러로 나온 ', 1) LIKE CONCAT('%', ?, '%')""").params(rn[0], rn[1], by, rn[0]).update();
            }
            changed[2] = renames.size();
        });
        if (changed[2] > 0) log.info("[데모] 컬러 이름 {}개를 영어로 바꿨어요 (고시 색상·상품 설명 포함)", changed[2]);
        if (changed[0] + changed[1] > 0) log.info("[데모] 분류 이름 {}개를 영어로, 제조국 {}개를 대한민국으로 바꿨어요", changed[0], changed[1]);
    }

    private static String readAll(Resource r) {
        try (var in = r.getInputStream()) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("데모 상품 파일을 못 읽었어요", e);
        }
    }

    private DemoAgentRequestSeeder agentRequestSeeder;

    @org.springframework.beans.factory.annotation.Autowired
    void agentRequests(DemoAgentRequestSeeder agentRequestSeeder) {
        this.agentRequestSeeder = agentRequestSeeder;
    }

    /** AI 에이전트 요청 기록 (V39, 하나도 없을 때만): {@link DemoAgentRequestSeeder} */
    private void seedAgentRequests() {
        if (agentRequestSeeder == null) return;
        try {
            agentRequestSeeder.seedIfEmpty();
        } catch (RuntimeException e) {
            log.warn("[데모] AI 에이전트 요청 기록 만들기 실패 (화면만 비어 보여요): {}", e.getMessage());
        }
    }

    /** 1년 운영 기록 (주문이 하나도 없을 때만): {@link DemoHistorySeeder} */
    private void seedHistory() {
        if (historySeeder == null || !demoHistory) return;
        var staff = jdbc.sql("""
                SELECT a.admin_id FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.role_code = 'SUPER' ORDER BY a.admin_id LIMIT 1""").query(Long.class).list();
        if (staff.isEmpty()) return;
        int n = historySeeder.seed(staff.get(0));
        if (n > 0) log.info("[데모] 1년 운영 기록: 주문 {}건을 만들었어요", n);
        else if (n == 0 && catchUp) {   // 이미 기록이 있으면: 마지막 주문 뒤로 비어 있는 날만 이어서 채워요
            int g = historySeeder.catchUp(staff.get(0), catchUpMinutes);
            if (g > 0) log.info("[데모] 빈 날 채우기: 주문 {}건을 더 만들었어요", g);
        }
    }

    /** 데모 리뷰 (리뷰가 하나도 없을 때만): 상품마다 2~7개. 진짜 주문·배송·구매 확정을 거쳐요 ({@link DemoReviewSeeder}) */
    private void seedReviews() {
        if (reviewSeeder == null || !demoReviews) return;
        var staff = jdbc.sql("""
                SELECT a.admin_id FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.role_code = 'SUPER' ORDER BY a.admin_id LIMIT 1""").query(Long.class).list();
        if (staff.isEmpty()) return;
        if (jdbc.sql("SELECT COUNT(*) FROM review").query(Long.class).single() > 0) {
            if (rewriteReviews) log.info("[데모] 데모 리뷰 문장 {}개를 다시 썼어요", reviewSeeder.rewriteTexts());
            return;
        }
        log.info("[데모] 리뷰를 만들어요. 주문·결제·배송·구매 확정을 진짜 흐름으로 거쳐서 1~3분 걸려요");
        int n = reviewSeeder.seed(staff.get(0));
        log.info("[데모] 리뷰 {}개를 만들었어요", n);
    }

    /**
     * 데모 할인 행사 2개 (행사가 하나도 없을 때만, shop.demo.promotions = true일 때만): 상품 목록·상세·주문에서 할인 가격을 바로 보려고.
     * 확정은 행사 서비스와 같은 규칙(T20 겹침·고정)을 DB 트리거가 지켜요. 작성 = 관리자1 (할인율 50% 이하라 승인 없이 확정)
     */
    /**
     * 데모 거래처 3곳 (거래처가 하나도 없을 때만). 1년 운영 기록을 만들 새 DB면 기록 안에서 1월 2일에 등록해요(DemoHistorySeeder).
     * 이미 있는 DB(발주 기능 전에 만든 DB)에도 켤 때 한 번 들어가요
     */
    private void seedPartners() {
        if (jdbc.sql("SELECT COUNT(*) FROM partner").query(Long.class).single() > 0) return;
        if (historySeeder != null && demoHistory && jdbc.sql("SELECT COUNT(*) FROM orders").query(Long.class).single() == 0) return;
        var staff = jdbc.sql("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' ORDER BY admin_id LIMIT 1").query(Long.class).list();
        if (staff.isEmpty()) return;
        String by = "ADMIN:" + staff.get(0);
        for (DemoPartners.Partner p : DemoPartners.ALL) {
            jdbc.sql("INSERT INTO partner (partner_name, business_no, main_phone, main_email, created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?)")
                    .params(p.name(), p.businessNo(), p.phone(), p.email(), by, by).update();
        }
        log.info("[데모] 거래처 3곳을 넣었어요");
    }

    private void seedPromotions() {
        if (!demoPromotions) return;
        if (jdbc.sql("SELECT COUNT(*) FROM promotion").query(Long.class).single() > 0) return;
        // 1년 운영 기록을 만들 새 DB면 행사도 그 기록 안에서 날짜별로 만들어요 (DemoHistorySeeder)
        if (historySeeder != null && demoHistory && jdbc.sql("SELECT COUNT(*) FROM orders").query(Long.class).single() == 0) return;
        var staff = jdbc.sql("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' ORDER BY admin_id LIMIT 1").query(Long.class).list();
        if (staff.isEmpty()) return;
        String by = "ADMIN:" + staff.get(0);
        tx.executeWithoutResult(s -> {
            dbSession.set(com.fashionshop.common.db.DbSession.ADMIN_ID, staff.get(0));
            seedPromotion("WINTER-OUTER-2026", "겨울 아우터 20%", "겨울 아우터 최대 20% 할인", "ALL", 20, "OUTER", by);
            seedPromotion("MEMBER-KNIT-2026", "회원 전용 니트 10%", "회원만 니트 10% 추가 할인", "MEMBER", 10, "KNIT", by);
        });
        log.info("[데모] 할인 행사 2개를 만들었어요 (겨울 아우터 20%, 회원 전용 니트 10%)");
    }

    /**
     * 가입 쿠폰: 가입하면 바로 1장 (조건 없이 5,000원 할인, 발급일부터 30일, 할인 상품에도 사용, 2026-12-17 사용자 결정).
     * 가입 쿠폰 정책이 하나도 없을 때만 만들어요 → 이미 있는 DB에도 켤 때 한 번 들어가고, 관리자가 멈추거나 바꾼 뒤에는 건드리지 않아요.
     * 발급은 가입 때 BenefitService.issueSignupCoupon이 해요(최근 90일 탈퇴 후 재가입이면 주지 않음, BN-41)
     */
    private void seedSignupCoupon() {
        if (!demoPromotions) return;
        if (jdbc.sql("SELECT COUNT(*) FROM coupon_policy WHERE coupon_purpose_type = 'COUPON_PURPOSE_TYPE.SIGNUP'").query(Long.class).single() > 0) return;
        var staff = jdbc.sql("SELECT admin_id FROM admin WHERE admin_type = 'ADMIN_TYPE.STAFF' ORDER BY admin_id LIMIT 1").query(Long.class).list();
        if (staff.isEmpty()) return;
        String by = "ADMIN:" + staff.get(0);
        // 새 DB(아직 고객 없음)면 운영 첫날(2026-01-01)에 만든 것처럼: 1월 가입자도 쿠폰을 받아요
        boolean fresh = clock != null && jdbc.sql("SELECT COUNT(*) FROM member").query(Long.class).single() == 0;
        tx.executeWithoutResult(s -> {
            if (fresh) clock.travelTo(java.time.LocalDateTime.of(2026, 1, 1, 0, 0));
            dbSession.set(com.fashionshop.common.db.DbSession.ADMIN_ID, staff.get(0));
            jdbc.sql("""
                    INSERT INTO coupon_policy (coupon_policy_code, coupon_name, coupon_purpose_type, coupon_kind_type, discount_type, discount_value,
                           max_discount_amount, min_order_amount, is_sale_item_allowed, is_first_purchase_only, target_scope_type, validity_type, valid_days,
                           issue_limit_type, display_text, created_by, updated_by)
                    VALUES ('SIGNUP-WELCOME', '가입 축하 5,000원 쿠폰', 'COUPON_PURPOSE_TYPE.SIGNUP', 'COUPON_KIND_TYPE.ORDER', 'COUPON_DISCOUNT_TYPE.AMOUNT', 5000,
                           NULL, 0, 1, 0, 'COUPON_SCOPE_TYPE.ALL', 'VALIDITY_TYPE.DAYS_FROM_ISSUE', 30,
                           'ISSUE_LIMIT_TYPE.ONCE', '조건 없이 5,000원 할인 · 할인 상품에도 사용 · 발급일부터 30일', ?, ?)""").params(by, by).update();
            jdbc.sql("""
                    UPDATE coupon_policy SET status = 'COUPON_POLICY_STATUS.ISSUING', issue_start_at = NOW(3), updated_by = ?
                     WHERE coupon_policy_code = 'SIGNUP-WELCOME'""").param(by).update();
        });
        log.info("[데모] 가입 쿠폰을 만들었어요 (조건 없이 5,000원, 30일). 이제 가입하면 바로 1장 받아요");
    }

    private void seedPromotion(String code, String name, String text, String target, int rate, String category, String by) {
        jdbc.sql("""
                INSERT INTO promotion (promotion_code, promotion_name, target_customer_type, discount_type, discount_value, start_at, end_at,
                       display_text, created_by, updated_by)
                VALUES (?, ?, ?, 'DISCOUNT_TYPE.RATE', ?, DATE(NOW()) - INTERVAL 3 DAY, DATE(NOW()) + INTERVAL 30 DAY, ?, ?, ?)""")
                .params(code, name, "PROMOTION_TARGET_CUSTOMER_TYPE." + target, rate, text, by, by).update();
        long id = jdbc.sql("SELECT promotion_id FROM promotion WHERE promotion_code = ?").param(code).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO promotion_product (promotion_id, product_id, add_source_type, created_by, updated_by)
                SELECT ?, p.product_id, 'ADD_SOURCE_TYPE.BULK_CONDITION', ?, ? FROM product p JOIN category c ON c.category_id = p.category_id
                  JOIN category pc ON pc.category_id = c.parent_category_id
                 WHERE pc.category_code = ? AND p.status = 'PRODUCT_STATUS.ON_SALE'""").params(id, by, by, category).update();
        jdbc.sql("UPDATE promotion SET status = 'PROMOTION_STATUS.CONFIRMED', updated_by = ? WHERE promotion_id = ?").params(by, id).update();
    }

    /** 관리자 2명: 둘 다 최고 관리자 (서로 OTP 초기화를 해 줄 수 있게, AD-35) */
    private void seedAdmins() {
        if (admins.countStaff() > 0) {
            log.info("[데모] 관리자가 이미 있어서 건너뛰어요");
            return;
        }
        if (demoAdminPassword.isBlank()) {
            throw new IllegalStateException(".env에 DEMO_ADMIN_PASSWORD가 없어요");
        }
        long system = admins.systemAdminId();
        // 첫 최고 관리자는 시스템 계정이 등록 (아직 최고 관리자가 없어서 T26 통과)
        long first = admins.createActiveStaff(system, "admin1@example.com", "데모관리자1", "운영팀", "SUPER", demoAdminPassword);
        // 두 번째는 첫 최고 관리자가 등록 (T26: 역할은 다른 최고 관리자만 줄 수 있음)
        admins.createActiveStaff(first, "admin2@example.com", "데모관리자2", "운영팀", "SUPER", demoAdminPassword);
        log.info("[데모] 관리자 2명을 만들었어요 (admin1@example.com, admin2@example.com)");
    }
}
