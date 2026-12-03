package com.fashionshop.common.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * 뼈대 단계 보안 설정: 공개 조회 API만 열고 나머지는 모두 막아요.
 * 로그인(회원·관리자)은 각 기능 단계에서 붙여요.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/api/common-codes", "/api/common-code-groups",
                        "/api/categories", "/api/products", "/api/products/*").permitAll()
                .requestMatchers("/error").permitAll()   // 404 같은 오류 응답이 403으로 바뀌지 않게
                .anyRequest().denyAll())
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable());
        return http.build();
    }

    /** 비밀번호 해시 (BCrypt). 관리자·회원 비밀번호에 써요. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
