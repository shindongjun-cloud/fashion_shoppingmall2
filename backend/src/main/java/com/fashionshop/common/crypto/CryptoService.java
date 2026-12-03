package com.fashionshop.common.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 개인정보 암호화(AES-256-GCM)와 검색값(HMAC-SHA256) 도구예요.
 * - 암호문 칸(○○_encrypted, VARBINARY): encrypt / decrypt
 * - 검색값 칸(○○_hash, CHAR(64)): hash  — 같은 값이면 같은 결과라서 "이 전화번호로 가입했나?"를 찾을 수 있어요
 * 키는 .env의 SHOP_ENC_KEY, SHOP_HASH_KEY (각각 32바이트 base64). 키를 잃으면 암호문을 읽을 수 없어요.
 */
@Service
public class CryptoService {

    private static final byte VERSION = 1;      // 나중에 키를 바꾸면 2, 3 … 으로 구분해요
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec encKey;
    private final SecretKeySpec hashKey;
    private final SecureRandom random = new SecureRandom();

    public CryptoService(@Value("${shop.crypto.enc-key}") String encKeyBase64,
                         @Value("${shop.crypto.hash-key}") String hashKeyBase64) {
        this.encKey = new SecretKeySpec(decodeKey(encKeyBase64, "SHOP_ENC_KEY"), "AES");
        this.hashKey = new SecretKeySpec(decodeKey(hashKeyBase64, "SHOP_HASH_KEY"), "HmacSHA256");
    }

    private static byte[] decodeKey(String base64, String name) {
        byte[] key = Base64.getDecoder().decode(base64.trim());
        if (key.length != 32) {
            throw new IllegalStateException(name + "는 32바이트(base64)여야 해요");
        }
        return key;
    }

    /** 저장 모양: [버전 1바이트][IV 12바이트][암호문 + 인증 태그] */
    public byte[] encrypt(String plain) {
        if (plain == null) return null;
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, encKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + IV_BYTES + ct.length).put(VERSION).put(iv).put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("암호화 실패", e);
        }
    }

    public String decrypt(byte[] data) {
        if (data == null) return null;
        if (data.length < 1 + IV_BYTES || data[0] != VERSION) {
            throw new IllegalArgumentException("모르는 암호문 형식이에요");
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, encKey, new GCMParameterSpec(TAG_BITS, data, 1, IV_BYTES));
            byte[] plain = c.doFinal(data, 1 + IV_BYTES, data.length - 1 - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("복호화 실패 (키가 다르거나 값이 바뀌었어요)", e);
        }
    }

    /** 검색값: HMAC-SHA256 → 소문자 16진수 64자 */
    public String hash(String plain) {
        if (plain == null) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hashKey);
            return HexFormat.of().formatHex(mac.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("해시 실패", e);
        }
    }
}
