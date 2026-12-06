package com.fashionshop.demo;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fashionshop.common.db.DbClock;
import com.fashionshop.inventory.InventoryAdminService;
import com.fashionshop.product.admin.ProductAdminService;
import com.fashionshop.product.admin.ProductAdminService.NewProduct;
import com.fashionshop.product.admin.ProductAdminService.SizeDef;

import tools.jackson.databind.json.JsonMapper;

/**
 * 데모 상품 넣기: products.json(Pexels 실사진 + 카테고리·컬러)을 읽어 상품 쓰기 함수로만 넣어요.
 * - 상품마다 "판매 시작일"을 2026-01~11월에 고르게 정하고, DB 시계를 그날 기준으로 돌려서
 *   작성(-3일, 관리자1) → 가격 확정(-2일, 관리자2) → 기초 입고(-1일) → 판매 시작(당일) 순서로 넣어요.
 * - 같은 seed(42)라서 몇 번을 다시 만들어도 같은 이름·가격·재고가 나와요.
 */
@Component
public class DemoProductSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoProductSeeder.class);

    // products.json 모양 (scripts/photo-pick.mjs build 가 만들어요)
    public record Catalog(String source, List<ColorDef> colors, List<TopCategory> categories) {}
    public record ColorDef(String code, String name, String hex, String family) {}
    public record TopCategory(String code, String name, List<LeafCategory> children) {}
    public record LeafCategory(String code, String name, String size, String notice, String season,
                               List<Long> price, List<DemoProduct> products) {}
    /** 상품 하나 = 컬러 목록 (첫 번째가 대표 컬러). name이 있으면 그 이름, 없으면 자동 이름 */
    public record DemoProduct(String name, List<Photo> colors) {}
    /** 컬러 하나: 대표 사진 url + 그 컬러 사진 여러 장(images, 없으면 url 1장) */
    public record Photo(String photoId, String url, List<String> images, String pageUrl, String photographer, String photographerUrl, String alt, String color) {}

    private final ProductAdminService products;
    private final InventoryAdminService inventory;
    private final DbClock clock;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public DemoProductSeeder(ProductAdminService products, InventoryAdminService inventory, DbClock clock,
                             TransactionTemplate tx, JdbcClient jdbc, JsonMapper json) {
        this.products = products;
        this.inventory = inventory;
        this.clock = clock;
        this.tx = tx;
        this.jdbc = jdbc;
        this.json = json;
    }

    public long productCount() {
        return jdbc.sql("SELECT COUNT(*) FROM product").query(Long.class).single();
    }

    /** @return 넣은 상품 수 (이미 상품이 있으면 0) */
    public int seed(Resource catalogFile, long writerAdminId, long approverAdminId) {
        if (!catalogFile.exists()) {
            log.warn("[데모] {} 가 없어서 상품을 넣지 않아요 (scripts/pexels-pick.mjs 로 만들어요)", catalogFile);
            return 0;
        }
        Catalog catalog;
        try (InputStream in = catalogFile.getInputStream()) {
            catalog = json.readValue(in, Catalog.class);
        } catch (IOException e) {
            throw new IllegalStateException("products.json을 읽을 수 없어요", e);
        }
        // 첫 대분류 코드가 이미 있으면 데모 상품을 넣은 것 (여러 번 켜도 늘지 않아요)
        boolean done = jdbc.sql("SELECT COUNT(*) FROM category WHERE category_code = ?")
                .param(catalog.categories().get(0).code()).query(Long.class).single() > 0;
        if (done) {
            log.info("[데모] 상품이 이미 있어서 건너뛰어요");
            return 0;
        }
        Random random = new Random(42);
        long started = System.currentTimeMillis();

        // 1) 기준 데이터: 2026-01-02 관리자1이 등록
        Masters m = tx.execute(s -> {
            clock.travelTo(LocalDateTime.of(2026, 1, 2, 9, 0));
            return createMasters(catalog, writerAdminId);
        });

        // 2) 상품: 판매 시작일 순서대로 (먼저 연 상품이 먼저 들어가요)
        List<Plan> plans = new ArrayList<>();
        Map<String, Integer> seqByLeaf = new HashMap<>();
        for (TopCategory top : catalog.categories()) {
            for (LeafCategory leaf : top.children()) {
                Set<String> usedNames = new HashSet<>();
                for (DemoProduct product : leaf.products()) {
                    int seq = seqByLeaf.merge(leaf.code(), 1, Integer::sum);
                    LocalDate day = saleDay(leaf.season(), random);
                    LocalDateTime saleStart = day.atTime(10, random.nextInt(6) * 10);
                    String name = product.name() != null ? product.name() : DemoNames.uniqueName(leaf.code(), random, usedNames);
                    long price = DemoNames.price(leaf.price().get(0), leaf.price().get(1), random);
                    plans.add(new Plan(leaf, product, seq, saleStart, name, price, random.nextLong()));
                }
            }
        }
        plans.sort((a, b) -> a.saleStart().compareTo(b.saleStart()));
        int n = 0;
        for (Plan p : plans) {
            tx.executeWithoutResult(s -> createOne(p, m, writerAdminId, approverAdminId));
            if (++n % 50 == 0) log.info("[데모] 상품 {} / {}", n, plans.size());
        }
        log.info("[데모] 상품 {}개를 넣었어요 ({}초)", n, (System.currentTimeMillis() - started) / 1000);
        return n;
    }

    /**
     * 판매 시작일: 시즌에 맞게 (실제 쇼핑몰처럼)
     * SS(봄·여름) 2~7월, FW(가을·겨울) 1~2월 + 8~11월, 시즌 없음(잡화·신발) 1~11월 전체
     */
    private static LocalDate saleDay(String season, Random random) {
        List<LocalDate[]> ranges = switch (season == null ? "" : season) {
            case "SS" -> List.<LocalDate[]>of(new LocalDate[] {LocalDate.of(2026, 2, 1), LocalDate.of(2026, 7, 31)});
            case "FW" -> List.of(new LocalDate[] {LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 28)},
                                 new LocalDate[] {LocalDate.of(2026, 8, 1), LocalDate.of(2026, 11, 30)});
            default -> List.<LocalDate[]>of(new LocalDate[] {LocalDate.of(2026, 1, 5), LocalDate.of(2026, 11, 30)});
        };
        long total = ranges.stream().mapToLong(r -> ChronoUnit.DAYS.between(r[0], r[1]) + 1).sum();
        long pick = (long) (random.nextDouble() * total);
        for (LocalDate[] r : ranges) {
            long len = ChronoUnit.DAYS.between(r[0], r[1]) + 1;
            if (pick < len) return r[0].plusDays(pick);
            pick -= len;
        }
        return ranges.get(0)[0];
    }

    private record Plan(LeafCategory leaf, DemoProduct product, int seq, LocalDateTime saleStart, String name, long price, long seed) {}

    private record Masters(Map<String, Long> leafIds, Map<String, Long> colorIds, Map<String, String> colorNames,
                           Map<String, Long> sizeGroups, long warehouseId) {}

    private Masters createMasters(Catalog catalog, long admin) {
        Map<String, Long> leafIds = new LinkedHashMap<>();
        int topOrder = 1;
        for (TopCategory top : catalog.categories()) {
            long topId = products.createCategory(admin, null, top.code(), top.name(), topOrder++);
            int leafOrder = 1;
            for (LeafCategory leaf : top.children()) {
                leafIds.put(leaf.code(), products.createCategory(admin, topId, leaf.code(), leaf.name(), leafOrder++));
            }
        }
        Map<String, Long> colorIds = new HashMap<>();
        Map<String, String> colorNames = new HashMap<>();
        int colorOrder = 1;
        for (ColorDef c : catalog.colors()) {
            colorIds.put(c.code(), products.createColor(admin, c.code(), c.name(), c.hex(), c.family(), colorOrder++));
            colorNames.put(c.code(), c.name());
        }
        Map<String, Long> groups = new HashMap<>();
        groups.put("TOP", products.createSizeGroup(admin, "상의 알파벳(S~XL)",
                List.of(new SizeDef("S", "S(90)"), new SizeDef("M", "M(95)"), new SizeDef("L", "L(100)"), new SizeDef("XL", "XL(105)"))));
        groups.put("BOTTOM", products.createSizeGroup(admin, "하의 인치(28~36)",
                List.of(new SizeDef("28", "28"), new SizeDef("30", "30"), new SizeDef("32", "32"), new SizeDef("34", "34"), new SizeDef("36", "36"))));
        List<SizeDef> shoes = new ArrayList<>();
        for (int mm = 250; mm <= 280; mm += 5) shoes.add(new SizeDef(String.valueOf(mm), mm + "mm"));
        groups.put("SHOES", products.createSizeGroup(admin, "신발 mm(250~280)", shoes));
        groups.put("FREE", products.createSizeGroup(admin, "프리 사이즈", List.of(new SizeDef("F", "FREE"))));
        long wh = inventory.createWarehouse(admin, "WH-ICN", "인천 물류센터", "22300", "인천광역시 중구 공항로 1 (데모 주소)");
        return new Masters(leafIds, colorIds, colorNames, groups, wh);
    }

    private void createOne(Plan p, Masters m, long writer, long approver) {
        LeafCategory leaf = p.leaf();
        Random r = new Random(p.seed());
        String term = leaf.season();
        String code = "26" + (term == null ? "AL" : term) + "-" + leaf.code().replace("-", "")
                + String.format("%03d", p.seq());
        List<Photo> photos = p.product().colors();
        for (Photo photo : photos) {
            if (m.colorIds().get(photo.color()) == null) throw new IllegalStateException("모르는 컬러 코드: " + photo.color());
        }
        // 설명·고시 문구에는 모든 컬러 이름 (예: "블랙, 네이비, 그레이")
        String colorName = String.join(", ", photos.stream().map(ph -> m.colorNames().get(ph.color())).toList());
        long groupId = m.sizeGroups().get(leaf.size());
        boolean socks = leaf.code().equals("ACC-SK");

        // 작성: 판매 시작 3일 전, 관리자1
        clock.travelTo(p.saleStart().minusDays(3));
        long productId = products.createProduct(writer, new NewProduct(code, p.name(), m.leafIds().get(leaf.code()),
                term == null ? null : 2026, term == null ? null : "SEASON_TERM." + term, groupId,
                "NOTICE_CATEGORY." + leaf.notice(), DemoNames.description(leaf.code(), p.name(), colorName, r),
                socks ? 10 : 5, socks ? "위생 상품이라 포장을 뜯거나 신은 뒤에는 교환·반품이 어려워요" : null));
        // 컬러마다: 컬러 → 사이즈별 SKU → 사진 (첫 컬러가 대표)
        List<Long> skus = new ArrayList<>();
        for (Photo photo : photos) {
            long pc = products.addColor(writer, productId, m.colorIds().get(photo.color()));
            skus.addAll(products.addSkusForAllSizes(writer, productId, pc));
            List<String> images = photo.images() == null || photo.images().isEmpty() ? List.of(photo.url()) : photo.images();
            int k = 0;
            for (String url : images) {
                products.addMedia(writer, productId, pc, url, m.colorNames().get(photo.color()) + " " + p.name() + (++k > 1 ? " " + k : ""));
            }
        }
        List<Long> sizeIds = jdbc.sql("SELECT size_id FROM size WHERE size_group_id = ? ORDER BY display_order")
                .param(groupId).query(Long.class).list();
        for (var e : DemoNames.measurements(leaf.code(), leaf.size(), sizeIds.size(), r).entrySet()) {
            for (int i = 0; i < sizeIds.size(); i++) {
                products.setMeasurement(writer, productId, e.getKey(), sizeIds.get(i),
                        e.getValue()[i].setScale(1, RoundingMode.HALF_UP));
            }
        }
        products.setNotices(writer, productId, DemoNames.notices(leaf.notice(), leaf.code(), colorName, p.saleStart(), r));
        products.createPriceDraft(writer, productId, p.saleStart(), p.price(), "첫 출시");

        // 가격 확정: 2일 전, 관리자2 (작성자 ≠ 확정자)
        clock.travelTo(p.saleStart().minusDays(2));
        products.confirmPrice(approver, productId, p.saleStart());

        // 기초 입고: 1일 전. SKU마다 0~30개, 약 10%는 0개(품절)
        clock.travelTo(p.saleStart().minusDays(1));
        Map<Long, Integer> qty = new LinkedHashMap<>();
        for (long sku : skus) qty.put(sku, r.nextInt(10) == 0 ? 0 : 1 + r.nextInt(30));
        inventory.receiveOpeningStock(writer, m.warehouseId(), qty);

        // 판매 시작: 당일
        clock.travelTo(p.saleStart());
        products.openSale(writer, productId, null);
    }

}
