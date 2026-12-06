package com.fashionshop.product.catalog;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 사진 출처(작가 + Unsplash). DB 상품 미디어 테이블에는 작가 칸이 없어서, 데모 사진 목록(demo/products.json)에서
 * 사진 주소 → 출처를 찾아 상세 화면에 보여 줘요. 목록에 없는 사진(직접 올린 사진 등)은 출처 없음.
 */
@Component
public class PhotoCredits {

    private static final Logger log = LoggerFactory.getLogger(PhotoCredits.class);

    public record Credit(String photographer, String photographerUrl, String pageUrl, String source) {}

    private final Map<String, Credit> byUrl = new HashMap<>();

    public PhotoCredits(JsonMapper json) {
        var file = new ClassPathResource("demo/products.json");
        if (!file.exists()) return;
        try (InputStream in = file.getInputStream()) {
            JsonNode root = json.readTree(in);
            for (JsonNode top : root.path("categories")) {
                for (JsonNode leaf : top.path("children")) {
                    // 상품 하나 = 컬러마다 사진 1장 (products[].colors[])
                    for (JsonNode product : leaf.path("products")) {
                        for (JsonNode p : product.path("colors")) {
                            if (p.path("photographer").asString(null) == null) continue;   // 직접 모은 사진은 작가 표시 없음
                            byUrl.put(p.path("url").asString(), new Credit(p.path("photographer").asString(),
                                    p.path("photographerUrl").asString(null), p.path("pageUrl").asString(null), "Unsplash"));
                        }
                    }
                }
            }
            log.info("사진 출처 {}개를 읽었어요", byUrl.size());
        } catch (Exception e) {
            log.warn("demo/products.json에서 사진 출처를 못 읽었어요: {}", e.getMessage());
        }
    }

    public Credit find(String url) {
        return byUrl.get(url);
    }

}
