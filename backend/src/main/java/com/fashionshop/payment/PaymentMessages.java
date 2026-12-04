package com.fashionshop.payment;

import java.util.Set;

/**
 * 결제 실패를 고객에게 어떻게 안내할지 (결제의 고객 안내 구분, FAIL_GUIDE_TYPE).
 * 토스 원문 메시지는 관리자만 보고, 고객에게는 우리가 정한 문구만 보여 줘요 (주소창으로 문구를 받지 않아요)
 */
public final class PaymentMessages {

    private PaymentMessages() {
    }

    static final Set<String> USER_STOPPED = Set.of("USER_CANCEL", "PAY_PROCESS_CANCELED", "PAY_PROCESS_ABORTED");
    static final Set<String> BALANCE = Set.of("NOT_ENOUGH_BALANCE", "INSUFFICIENT_BALANCE", "EXCEED_MAX_DAILY_PAYMENT_COUNT");

    /** 결제창을 열기 전 위젯 입력 확인(NEED_…: 카드사를 안 고름 등)이나 고객이 멈춘 경우 = 결제 "포기" (돈과 무관) */
    static boolean userStopped(String code) {
        return code != null && (USER_STOPPED.contains(code) || code.startsWith("NEED_"));
    }

    /** 토스 오류 코드 → 고객 안내 구분 */
    static String guideFor(String code) {
        if (code == null) return "FAIL_GUIDE_TYPE.RETRY";
        if (userStopped(code)) return "FAIL_GUIDE_TYPE.RETRY";
        if (BALANCE.contains(code)) return "FAIL_GUIDE_TYPE.CHECK_BALANCE";
        if (code.contains("CARD") || code.startsWith("REJECT_") || code.startsWith("EXCEED_") || code.startsWith("INVALID_STOPPED")) {
            return "FAIL_GUIDE_TYPE.CARD_COMPANY";
        }
        if (code.startsWith("NOT_SUPPORTED") || code.startsWith("NOT_AVAILABLE") || code.equals("UNSUPPORTED_METHOD")) {
            return "FAIL_GUIDE_TYPE.OTHER_METHOD";
        }
        return "FAIL_GUIDE_TYPE.RETRY";
    }

    /** 고객 안내 구분 → 화면 문구 */
    public static String guide(String guideType) {
        if (guideType == null) return null;
        return switch (guideType) {
            case "FAIL_GUIDE_TYPE.OTHER_METHOD" -> "이 결제 수단은 지금 쓸 수 없어요. 다른 결제 수단으로 해 주세요";
            case "FAIL_GUIDE_TYPE.CARD_COMPANY" -> "카드사에서 승인하지 않았어요. 카드사에 문의하거나 다른 카드로 해 주세요";
            case "FAIL_GUIDE_TYPE.CHECK_BALANCE" -> "잔액이나 한도가 부족해요. 확인하고 다시 해 주세요";
            default -> "결제가 끝나지 않았어요. 다시 시도해 주세요";
        };
    }
}
