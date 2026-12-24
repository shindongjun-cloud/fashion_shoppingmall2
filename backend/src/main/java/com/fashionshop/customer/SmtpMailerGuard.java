package com.fashionshop.customer;

/**
 * 안전장치 (2026-12-24 보안 점검 2차 A3): 내 PC의 가짜 메일함(Mailpit, localhost)으로 보내는 설정인데 바깥 주소로 서비스하려고 하면 켜지지 않아요.
 * 가짜 메일함에는 모든 회원의 인증 코드가 모이고 비밀번호도 없어서, 그대로 배포하면 누구나 남의 코드를 볼 수 있어요.
 * SmtpMailer가 만들어질 때 불러요 (테스트에서도 바로 불러 확인해요)
 */
public final class SmtpMailerGuard {

    private SmtpMailerGuard() {
    }

    public static void check(String mailHost, String publicBaseUrl) {
        boolean localMailbox = mailHost == null || mailHost.isBlank() || mailHost.equals("localhost") || mailHost.startsWith("127.");
        String site = publicBaseUrl == null ? "" : publicBaseUrl.strip().toLowerCase();
        boolean publicSite = !site.isEmpty() && !site.contains("://localhost") && !site.contains("://127.");
        if (localMailbox && publicSite) {
            throw new IllegalStateException("데모 메일함(localhost)으로 메일을 보내는 설정으로 바깥 주소(" + publicBaseUrl + ")에 배포하려고 해요. "
                    + "실제 메일 발송 업체를 설정하거나(spring.mail.host) 내 PC에서만 켜 주세요");
        }
    }
}
