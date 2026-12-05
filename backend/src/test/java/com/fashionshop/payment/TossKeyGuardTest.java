package com.fashionshop.payment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** 출시 전에는 테스트 결제만: 실제 키(live_)가 들어오면 서버가 켜지지 않아요 (Spring 없이 검사만) */
class TossKeyGuardTest {

    @Test
    void 테스트_키와_빈_값은_통과한다() {
        assertThatCode(() -> TossClient.requireTestKeys("test_gsk_abc", "test_gck_abc")).doesNotThrowAnyException();
        assertThatCode(() -> TossClient.requireTestKeys("", "")).doesNotThrowAnyException();
        assertThatCode(() -> TossClient.requireTestKeys(TossClient.unquote("\"test_gsk_abc\""), "test_gck_abc")).doesNotThrowAnyException();
    }

    @Test
    void 실제_키나_알_수_없는_키면_서버를_켜지_않는다() {
        assertThatThrownBy(() -> TossClient.requireTestKeys("live_gsk_abc", "test_gck_abc"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("TOSS_SECRET_KEY");
        assertThatThrownBy(() -> TossClient.requireTestKeys("test_gsk_abc", "live_gck_abc"))
                .hasMessageContaining("NEXT_PUBLIC_TOSS_CLIENT_KEY");
        assertThatThrownBy(() -> TossClient.requireTestKeys("sk_abc", ""))
                .hasMessageContaining("테스트 키(test_…)가 아니에요");
    }
}
