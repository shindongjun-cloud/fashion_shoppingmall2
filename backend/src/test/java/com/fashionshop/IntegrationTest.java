package com.fashionshop;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * 통합 테스트의 바탕: Docker로 일회용 MySQL 8.4를 띄우고, 개발 DB와 똑같이
 * shop_owner(Flyway) / shop_app(앱) 두 계정으로 접속해요. 모든 테스트가 컨테이너 하나를 같이 써요.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
// 테스트는 모두 127.0.0.1에서 와요. 속도 제한은 끄고, RateLimitTest가 자기 @TestPropertySource로 다시 켜요(하위 클래스 설정이 이겨요)
@org.springframework.test.context.TestPropertySource(properties = "shop.rate-limit.enabled=false")
public abstract class IntegrationTest {

    @org.springframework.beans.factory.annotation.Autowired
    protected org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;   // 데모 관리자 넣기(DemoDataRunner)에 필요

    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("shop")
            .withUsername("shop_owner")
            .withPassword("owner-test-pw")
            .withEnv("SHOP_DB_APP_PASSWORD", "app-test-pw")
            .withEnv("TZ", "Asia/Seoul")
            .withCopyFileToContainer(MountableFile.forHostPath("../docker/mysql-init/01-app-user.sh"),
                    "/docker-entrypoint-initdb.d/01-app-user.sh")
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci",
                    "--log-bin-trust-function-creators=1", "--default-time-zone=+09:00");

    static {
        MYSQL.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", () -> "shop_app");
        r.add("spring.datasource.password", () -> "app-test-pw");
        // 연결을 1개로: "트랜잭션이 끝나면 세션 변수가 비워지는지"를 같은 연결에서 확인하려고
        r.add("spring.datasource.hikari.maximum-pool-size", () -> "1");
        r.add("spring.flyway.user", () -> "shop_owner");
        r.add("spring.flyway.password", () -> "owner-test-pw");
        // 테스트 전용 키 (32바이트 0, 실제 키 아님)
        r.add("shop.crypto.enc-key", () -> "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        r.add("shop.crypto.hash-key", () -> "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=");
        r.add("shop.demo.admin-password", () -> "test-admin-password-1234");
        r.add("shop.demo.customer-password", () -> "testCustomer1234");
        r.add("shop.jobs.enabled", () -> "false");   // 정기 작업은 테스트가 직접 불러요
        r.add("shop.shipping.photo-dir", () -> "build/test-packing-photos");   // 포장 사진은 빌드 폴더에
    }
}
