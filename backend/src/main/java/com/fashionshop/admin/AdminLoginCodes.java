package com.fashionshop.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 관리자 로그인 방식 (2026-12-17, 사용자 결정: 포트폴리오 데모는 간단하게).
 * - OTP(기본, 실제 운영): 이메일 + 비밀번호 + OTP 앱 6자리 (축소 설계 10-admin AD-03·AD-73 그대로)
 * - CODE(데모 프로필): 이메일 + 비밀번호 + [인증번호 받기]로 관리자 이메일(데모: Mailpit 메일함)에 온 6자리.
 *   2026-12-24 보안 점검 뒤 화면 표시를 없앴어요 (화면에 보이면 비밀번호만 알면 들어와요)
 * 인증번호는 서버 메모리에만 원문 대신 해시로, 5분, 5번 틀리면 버려요, 한 번 쓰면 끝. 서버를 다시 켜면 사라져요(다시 받으면 돼요).
 * ⚠️ 이메일 인증번호는 OTP 앱보다 약해요(메일 계정이 털리면 같이 털려요). 실제 운영에서는 OTP로 켜요 (검증 필요)
 */
@Component
public class AdminLoginCodes {

    public enum Purpose { LOGIN, REVERIFY }

    public static final int VALID_SECONDS = 300;
    private static final int MAX_TRIES = 5;

    private record Pending(String hash, Instant expires, int tries) {
    }

    private final boolean enabled;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public AdminLoginCodes(@Value("${shop.admin.login-mode:OTP}") String mode) {
        this.enabled = "CODE".equalsIgnoreCase(mode.trim());
    }

    /** true = 인증번호 방식(데모), false = OTP 앱 방식 */
    public boolean enabled() {
        return enabled;
    }

    /** 새 인증번호 6자리 (같은 관리자·용도의 이전 번호는 버려요) */
    public String issue(long adminId, Purpose purpose) {
        String code = String.format("%06d", random.nextInt(1_000_000));
        pending.put(key(adminId, purpose), new Pending(hash(code), Instant.now().plusSeconds(VALID_SECONDS), 0));
        return code;
    }

    /** 맞으면 true이고 그 번호는 끝(재사용 불가). 틀리면 횟수를 세고 5번이면 버려요 */
    public boolean verify(long adminId, Purpose purpose, String code) {
        String k = key(adminId, purpose);
        Pending p = pending.get(k);
        if (p == null || code == null) return false;
        if (Instant.now().isAfter(p.expires())) {
            pending.remove(k);
            return false;
        }
        if (MessageDigest.isEqual(p.hash().getBytes(StandardCharsets.UTF_8), hash(code.trim()).getBytes(StandardCharsets.UTF_8))) {
            pending.remove(k);
            return true;
        }
        if (p.tries() + 1 >= MAX_TRIES) pending.remove(k);
        else pending.put(k, new Pending(p.hash(), p.expires(), p.tries() + 1));
        return false;
    }

    private static String key(long adminId, Purpose purpose) {
        return adminId + ":" + purpose;
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
