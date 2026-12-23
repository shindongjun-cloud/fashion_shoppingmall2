package com.fashionshop.admin;

import java.net.InetAddress;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 관리자 허용 IP (설계: 공통 코드 "관리자 허용 IP", 설정 값 = CIDR, X-43).
 * 로그인할 때 접속 IP가 사용 중인 대역 중 하나에 들어가면 그 세션은 "허용 IP 세션"이에요. 개인정보 열람은 허용 IP 세션에서만 돼요.
 * 대역을 바꾸면 다음 로그인부터 적용돼요(이미 열린 세션은 그대로).
 */
@Component
public class AdminAllowedIps {

    private final JdbcClient jdbc;

    public AdminAllowedIps(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 사용 중인 대역 (CIDR 글자) */
    public List<String> ranges() {
        return jdbc.sql("""
                SELECT setting_value FROM common_code
                 WHERE code_group_id = 'ADMIN_ALLOWED_IP' AND status = 'ACTIVE' AND setting_value IS NOT NULL ORDER BY display_order""")
                .query(String.class).list();
    }

    public boolean allows(String ip) {
        if (ip == null || ip.isBlank()) return false;
        for (String cidr : ranges()) {
            if (contains(cidr, ip)) return true;
        }
        return false;
    }

    /** CIDR 대역 안에 IP가 들어가나. 글자가 틀리면 false (점검 X-43이 틀린 값을 찾아요) */
    public static boolean contains(String cidr, String ip) {
        try {
            String[] p = cidr.strip().split("/");
            byte[] net = InetAddress.ofLiteral(p[0]).getAddress();
            byte[] adr = InetAddress.ofLiteral(ip.strip()).getAddress();
            if (net.length != adr.length) return false;
            int bits = p.length > 1 ? Integer.parseInt(p[1]) : net.length * 8;
            if (bits < 0 || bits > net.length * 8) return false;
            for (int i = 0; i < net.length; i++) {
                int take = Math.min(8, Math.max(0, bits - i * 8));
                int mask = take == 0 ? 0 : (0xFF << (8 - take)) & 0xFF;
                if ((net[i] & mask) != (adr[i] & mask)) return false;
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
