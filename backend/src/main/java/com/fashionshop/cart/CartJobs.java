package com.fashionshop.cart;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 장바구니 매일 정리: 마지막으로 담은 지 30일 지난 줄 삭제 (V-4, 매일 새벽 4시) */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "shop.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class CartJobs {

    static final Logger log = LoggerFactory.getLogger(CartJobs.class);

    private final CartService cart;

    CartJobs(CartService cart) {
        this.cart = cart;
    }

    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    void run() {
        if (com.fashionshop.common.SeedGate.busy()) return;   // 데모 데이터를 만드는 중이면 건너뛰어요
        try {
            int n = cart.purgeExpired();
            if (n > 0) log.info("장바구니 30일 지난 줄 {}개 정리", n);
        } catch (RuntimeException e) {
            log.error("장바구니 정리 작업 실패: {}", e.getMessage());
        }
    }
}
