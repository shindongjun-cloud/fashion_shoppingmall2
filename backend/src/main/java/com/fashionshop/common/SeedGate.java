package com.fashionshop.common;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 데모 데이터(과거 1년 운영 기록)를 만드는 동안 켜 두는 표시.
 * 켜져 있으면 정기 작업(자동 구매 확정·적립금 소멸·탈퇴 완료 등)이 이번 회차를 건너뛰어요.
 * 정기 작업은 "진짜 지금" 시각으로 돌아서, 과거로 돌려 만든 주문을 오늘 날짜로 처리해 버리기 때문이에요.
 */
public final class SeedGate {

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    private SeedGate() {
    }

    public static boolean busy() {
        return BUSY.get();
    }

    public static void set(boolean busy) {
        BUSY.set(busy);
    }
}
