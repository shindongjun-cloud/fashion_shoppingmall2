package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;

/** 회원가입·로그인 API를 브라우저처럼(쿠키 유지) 불러 봐요 */
@ExtendWith(OutputCaptureExtension.class)
class CustomerAuthTest extends IntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String PW = "authPass1234";

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerAccountService accounts;

    /** 쿠키를 기억하는 작은 브라우저 */
    class Browser {
        final CookieManager cookies = new CookieManager();
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        /** 쓰기 요청: 화면처럼 XSRF-TOKEN 쿠키 값을 헤더로 보내요 (withCsrf=false면 일부러 빼요) */
        HttpResponse<String> post(String path, String json, boolean withCsrf) throws Exception {
            if (withCsrf && cookie("XSRF-TOKEN") == null) get("/api/csrf");
            var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json));
            if (withCsrf) b.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String json) throws Exception {
            return post(path, json, true);
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals(name))
                    .map(HttpCookie::getValue).findFirst().orElse(null);
        }
    }

    private String uniq() {
        return "au" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
    }

    private long member(String loginId) {
        String email = loginId + "@example.com";
        var code = accounts.requestSignupCode(email);
        return accounts.completeSignup(code.verificationId(), code.code(), new SignupForm(email, "김로그", LocalDate.of(1992, 5, 5),
                "010-0222-3333", LoginType.OWN, loginId, PW, null, false, null)).memberId();
    }

    private static String loginJson(String id, String pw, boolean remember) {
        return "{\"loginId\":\"" + id + "\",\"password\":\"" + pw + "\",\"remember\":" + remember + "}";
    }

    @Test
    void 가입하면_바로_로그인되고_로그아웃하면_쿠키가_더는_통하지_않는다(CapturedOutput output) throws Exception {
        Browser b = new Browser();
        String u = uniq();
        String email = u + "@example.com";

        var sent = b.post("/api/auth/signup/code", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).isEqualTo(200);
        assertThat(sent.body()).doesNotContain("demoCode");   // 데모가 아니면 코드는 화면(응답)에 절대 안 나가요
        long verificationId = Long.parseLong(sent.body().replaceAll(".*\"verificationId\":(\\d+).*", "$1"));
        // 같은 이메일로 1분 안에 또 요청하면 거부
        assertThat(b.post("/api/auth/signup/code", "{\"email\":\"" + email + "\"}").statusCode()).isEqualTo(400);

        // 개발용 메일: 서버 로그에서 코드 읽기
        Matcher m = Pattern.compile("가입 인증 코드: (\\d{6})").matcher(output.getOut());
        String code = null;
        while (m.find()) code = m.group(1);
        assertThat(code).isNotNull();

        // 휴대폰 인증 (데모: 가짜 문자 → 개발용은 서버 로그): 받기 → 1분 안 재요청 거부 → 틀리면 횟수 → 맞으면 확인됨
        var phoneSent = b.post("/api/auth/phone/code", "{\"phone\":\"010-0333-4444\"}");
        assertThat(phoneSent.statusCode()).as(phoneSent.body()).isEqualTo(200);
        assertThat(phoneSent.body()).doesNotContain("demoCode");
        long phoneId = Long.parseLong(phoneSent.body().replaceAll(".*\"verificationId\":(\\d+).*", "$1"));
        assertThat(b.post("/api/auth/phone/code", "{\"phone\":\"010-0333-4444\"}").body()).contains("1분에 한 번");
        Matcher pm = Pattern.compile("인증번호: (\\d{6})").matcher(output.getOut());
        String phoneCode = null;
        while (pm.find()) phoneCode = pm.group(1);
        assertThat(phoneCode).isNotNull();
        String wrong = phoneCode.equals("000000") ? "111111" : "000000";
        assertThat(b.post("/api/auth/phone/verify", "{\"verificationId\":" + phoneId + ",\"phone\":\"01003334444\",\"code\":\"" + wrong + "\"}").body())
                .contains("맞지 않아요 (1/5)");
        // 다른 번호로는 같은 인증을 쓸 수 없어요
        assertThat(b.post("/api/auth/phone/verify", "{\"verificationId\":" + phoneId + ",\"phone\":\"010-0333-5555\",\"code\":\"" + phoneCode + "\"}").body())
                .contains("찾을 수 없어요");
        assertThat(b.post("/api/auth/phone/verify", "{\"verificationId\":" + phoneId + ",\"phone\":\"010-0333-4444\",\"code\":\"" + phoneCode + "\"}").statusCode())
                .isEqualTo(200);

        String body = "{\"verificationId\":" + verificationId + ",\"code\":\"" + code + "\",\"email\":\"" + email
                + "\",\"name\":\"이로그인\",\"birthDate\":\"1994-07-01\",\"phone\":\"010-0333-4444\",\"loginId\":\"" + u
                + "\",\"password\":\"" + PW + "\",\"agreeService\":true,\"agreePrivacy\":true,\"agreePurchase\":%s,\"agreeMarketing\":false,\"phoneVerificationId\":%s}";
        // 휴대폰 인증이 없으면 거부
        assertThat(b.post("/api/auth/signup", body.formatted("true", "null")).body()).contains("휴대폰 인증을 먼저");
        // 필수 약관 하나라도 빠지면 거부
        var noAgree = b.post("/api/auth/signup", body.formatted("false", phoneId));
        assertThat(noAgree.statusCode()).isEqualTo(400);
        assertThat(noAgree.body()).contains("C-64");

        var signup = b.post("/api/auth/signup", body.formatted("true", phoneId));
        assertThat(signup.statusCode()).as(signup.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT status FROM phone_verification WHERE phone_verification_id = ?", String.class, phoneId)).isEqualTo("USED");
        String setCookie = signup.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("shop_session=")).findFirst().orElseThrow();
        assertThat(setCookie).contains("HttpOnly").contains("SameSite=Lax").doesNotContain("Max-Age");   // 브라우저를 닫으면 사라지는 쿠키
        String token = b.cookie("shop_session");
        // DB에는 토큰 원문이 없어요 (검색값만)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM session WHERE session_token_hash = ?", Long.class, token)).isZero();

        var me = b.get("/api/me");
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("이**인").contains(u);

        assertThat(b.post("/api/auth/logout", "{}").statusCode()).isEqualTo(204);
        assertThat(b.get("/api/me").statusCode()).isEqualTo(401);
        // 지운 쿠키를 다시 넣어도 이미 끝난 세션이라 안 통해요
        Browser thief = new Browser();
        HttpCookie stolen = new HttpCookie("shop_session", token);
        stolen.setPath("/");
        stolen.setVersion(0);
        thief.cookies.getCookieStore().add(URI.create("http://localhost:" + port), stolen);
        assertThat(thief.get("/api/me").statusCode()).isEqualTo(401);
    }

    @Test
    void CSRF_토큰이_없는_쓰기_요청은_막혀요() throws Exception {
        String u = uniq();
        member(u);
        Browser b = new Browser();
        assertThat(b.post("/api/auth/login", loginJson(u, PW, false), false).statusCode()).isEqualTo(403);
        assertThat(b.post("/api/auth/login", loginJson(u, PW, false), true).statusCode()).isEqualTo(200);
    }

    @Test
    void 비밀번호를_10번_틀리면_잠기고_맞는_비밀번호도_거부된다() throws Exception {
        String u = uniq();
        member(u);
        Browser b = new Browser();
        // 없는 아이디·틀린 비밀번호·잠김은 모두 똑같은 말, 횟수도 안 보여요 (보안 점검 V3: 있는 아이디를 골라낼 수 없게)
        String nobody = b.post("/api/auth/login", loginJson("nobody" + u, PW, false)).body();
        assertThat(nobody).contains("아이디 또는 비밀번호가 틀렸어요");
        for (int i = 1; i <= 10; i++) {
            assertThat(b.post("/api/auth/login", loginJson(u, "wrong1234", false)).body()).isEqualTo(nobody);
        }
        // 잠긴 뒤에는 맞는 비밀번호도 거부하고, 맞았다는 것도 알려 주지 않아요
        var right = b.post("/api/auth/login", loginJson(u, PW, false));
        assertThat(right.statusCode()).isEqualTo(400);
        assertThat(right.body()).isEqualTo(nobody);
        assertThat(jdbc.queryForObject("SELECT status FROM login_method WHERE login_id = ?", String.class, u)).isEqualTo("LOGIN_METHOD_STATUS.LOCKED");
    }

    @Test
    void 정지되면_로그인도_못하고_이미_로그인한_쿠키도_막힌다() throws Exception {
        String u = uniq();
        long id = member(u);
        Browser b = new Browser();
        assertThat(b.post("/api/auth/login", loginJson(u, PW, false)).statusCode()).isEqualTo(200);
        accounts.suspend(1, id, "테스트 정지");
        assertThat(b.get("/api/me").statusCode()).isEqualTo(401);
        var again = b.post("/api/auth/login", loginJson(u, PW, false));
        assertThat(again.statusCode()).isEqualTo(400);
        assertThat(again.body()).contains("정지");
    }

    @Test
    void 상태_유지는_30일_쿠키_아니면_12시간이_지나면_끝난다() throws Exception {
        String u = uniq();
        member(u);
        Browser keep = new Browser();
        var r = keep.post("/api/auth/login", loginJson(u, PW, true));
        assertThat(r.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("shop_session=")).findFirst().orElseThrow())
                .contains("Max-Age=2592000");

        Browser shortOne = new Browser();
        assertThat(shortOne.post("/api/auth/login", loginJson(u, PW, false)).statusCode()).isEqualTo(200);
        assertThat(shortOne.get("/api/me").statusCode()).isEqualTo(200);
        // 13시간 전에 로그인한 것으로 바꾸면 (만료 = 1시간 전) 더는 통하지 않아요
        jdbc.update("""
                UPDATE session SET created_at = NOW(3) - INTERVAL 13 HOUR, expires_at = NOW(3) - INTERVAL 1 HOUR
                 WHERE customer_id = (SELECT member_id FROM login_method WHERE login_id = ?) AND is_remember_login = 0""", u);
        assertThat(shortOne.get("/api/me").statusCode()).isEqualTo(401);
        assertThat(keep.get("/api/me").statusCode()).isEqualTo(200);
    }
}
