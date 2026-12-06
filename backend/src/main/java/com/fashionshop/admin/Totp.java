package com.fashionshop.admin;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OTP(시간 기반 일회용 비밀번호, RFC 6238). Google Authenticator·Microsoft Authenticator 같은 앱이 쓰는 방식이에요.
 * - 비밀값(Base32 글자)을 서버와 OTP 앱이 함께 갖고, 30초마다 둘이 같은 6자리 숫자를 계산해요.
 * - 휴대폰 시계가 조금 어긋나도 되게 앞뒤 30초까지 맞는 것으로 봐요.
 */
public final class Totp {

    public static final int DIGITS = 6;
    public static final int STEP_SECONDS = 30;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Totp() {
    }

    /** 새 비밀값: 20바이트 난수 → Base32 32글자 */
    public static String newSecret() {
        byte[] bytes = new byte[20];
        RANDOM.nextBytes(bytes);
        return Base32.encode(bytes);
    }

    /** 그 시각의 6자리 코드 (테스트·확인용) */
    public static String codeAt(String base32Secret, Instant time) {
        return code(Base32.decode(base32Secret), time.getEpochSecond() / STEP_SECONDS);
    }

    /** 입력한 코드가 맞나 (지금 ± 30초) */
    public static boolean verify(String base32Secret, String input, Instant now) {
        return matchedStep(base32Secret, input, now) >= 0;
    }

    /** 맞으면 그 코드의 30초 칸 번호, 틀리면 -1 (재사용 방지에 써요) */
    public static long matchedStep(String base32Secret, String input, Instant now) {
        if (base32Secret == null || input == null) return -1;
        String digits = input.replaceAll("\\s", "");
        if (!digits.matches("\\d{" + DIGITS + "}")) return -1;
        byte[] key = Base32.decode(base32Secret);
        long step = now.getEpochSecond() / STEP_SECONDS;
        long matched = -1;
        for (long s = step - 1; s <= step + 1; s++) {
            // 시간 차로 맞는 칸을 짐작하지 못하게 세 칸을 모두 비교해요
            if (java.security.MessageDigest.isEqual(code(key, s).getBytes(), digits.getBytes())) matched = s;
        }
        return matched;
    }

    /**
     * 코드 확인 + 재사용 방지 (V32): 맞고, 그 칸이 마지막으로 받아 준 칸보다 뒤일 때만 받아 주고 칸을 남겨요.
     * 한 줄 UPDATE라 같은 코드가 동시에 와도 한 번만 통과해요. 같은(또는 더 이전) 코드를 다시 넣으면 false
     */
    public static boolean verifyOnce(JdbcClient jdbc, long adminId, String base32Secret, String input, Instant now) {
        long step = matchedStep(base32Secret, input, now);
        if (step < 0) return false;
        return jdbc.sql("UPDATE admin SET otp_last_used_step = ? WHERE admin_id = ? AND (otp_last_used_step IS NULL OR otp_last_used_step < ?)")
                .params(step, adminId, step).update() == 1;
    }

    /** OTP 앱에 등록하는 주소 (QR 코드 내용과 같아요) */
    public static String otpauthUri(String issuer, String account, String base32Secret) {
        String label = java.net.URLEncoder.encode(issuer + ":" + account, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/" + label + "?secret=" + base32Secret + "&issuer="
                + java.net.URLEncoder.encode(issuer, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20")
                + "&digits=" + DIGITS + "&period=" + STEP_SECONDS;
    }

    private static String code(byte[] key, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = h[h.length - 1] & 0x0f;
            int bin = ((h[offset] & 0x7f) << 24) | ((h[offset + 1] & 0xff) << 16) | ((h[offset + 2] & 0xff) << 8) | (h[offset + 3] & 0xff);
            return String.format("%0" + DIGITS + "d", bin % (int) Math.pow(10, DIGITS));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("OTP 계산 실패", e);
        }
    }

    /** Base32 (OTP 앱이 읽는 글자 형식: A~Z, 2~7) */
    static final class Base32 {
        private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

        static String encode(byte[] data) {
            StringBuilder sb = new StringBuilder();
            int buffer = 0, bits = 0;
            for (byte b : data) {
                buffer = (buffer << 8) | (b & 0xff);
                bits += 8;
                while (bits >= 5) {
                    sb.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
                    bits -= 5;
                }
            }
            if (bits > 0) sb.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
            return sb.toString();
        }

        static byte[] decode(String text) {
            String s = text.replace("=", "").replace(" ", "").toUpperCase(java.util.Locale.ROOT);
            ByteBuffer out = ByteBuffer.allocate(s.length() * 5 / 8);
            int buffer = 0, bits = 0;
            for (char c : s.toCharArray()) {
                int v = ALPHABET.indexOf(c);
                if (v < 0) throw new IllegalArgumentException("OTP 비밀값 형식이 아니에요");
                buffer = (buffer << 5) | v;
                bits += 5;
                if (bits >= 8) {
                    out.put((byte) ((buffer >> (bits - 8)) & 0xff));
                    bits -= 8;
                }
            }
            return java.util.Arrays.copyOf(out.array(), out.position());
        }
    }
}
