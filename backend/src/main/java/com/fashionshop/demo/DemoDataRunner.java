package com.fashionshop.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.fashionshop.admin.AdminAccountService;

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

    public DemoDataRunner(AdminAccountService admins, @Value("${shop.demo.admin-password:}") String demoAdminPassword,
                          DemoProductSeeder productSeeder, JdbcClient jdbc,
                          @Value("${shop.demo.products-file:classpath:demo/products.json}") Resource productsFile,
                          DemoCustomerSeeder customerSeeder, @Value("${shop.demo.customer-count:500}") int customerCount,
                          @Value("${shop.demo.customer-password:}") String demoCustomerPassword) {
        this.productsFile = productsFile;
        this.customerSeeder = customerSeeder;
        this.customerCount = customerCount;
        this.demoCustomerPassword = demoCustomerPassword;
        this.productSeeder = productSeeder;
        this.jdbc = jdbc;
        this.admins = admins;
        this.demoAdminPassword = demoAdminPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedAdmins();
        seedProducts();
        seedCustomers();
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
