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
        seedCustomers();
        seedPromotions();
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
     * 데모 할인 행사 2개 (행사가 하나도 없을 때만, shop.demo.promotions = true일 때만): 상품 목록·상세·주문에서 할인 가격을 바로 보려고.
     * 확정은 행사 서비스와 같은 규칙(T20 겹침·고정)을 DB 트리거가 지켜요. 작성 = 관리자1 (할인율 50% 이하라 승인 없이 확정)
     */
    private void seedPromotions() {
        if (!demoPromotions) return;
        if (jdbc.sql("SELECT COUNT(*) FROM promotion").query(Long.class).single() > 0) return;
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
