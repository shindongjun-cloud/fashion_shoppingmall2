package com.fashionshop;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fashionshop.admin.AdminAccountService;
import com.fashionshop.cart.CartService;
import com.fashionshop.cart.CartService.Item;
import com.fashionshop.cart.CartService.LineState;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.LoginType;
import com.fashionshop.customer.CustomerAccountService.SignupForm;
import com.fashionshop.inventory.InventoryAdminService;
import com.fashionshop.product.admin.ProductAdminService;
import com.fashionshop.product.admin.ProductAdminService.NewProduct;
import com.fashionshop.product.admin.ProductAdminService.SizeDef;

/** 장바구니: 담기(재고·수량 한도), 수량·선택, 지금 가격·재고로 다시 계산, 1회 최대 구매 수량 안내, 합치기, 30일 정리 */
class CartTest extends IntegrationTest {

    static final AtomicInteger SEQ = new AtomicInteger();
    static final String PW = "cartPass1234";

    @LocalServerPort int port;
    @Autowired ProductAdminService products;
    @Autowired InventoryAdminService inventory;
    @Autowired AdminAccountService admins;
    @Autowired CustomerAccountService accounts;
    @Autowired CartService cart;
    @Autowired JdbcTemplate jdbc;

    long writer;
    long approver;
    String tag;
    String skuM;   // 재고 5개
    String skuL;   // 재고 0개 (품절)
    String draftSku;   // 판매 시작 전 상품

    @BeforeEach
    void setUp() {
        if (admins.countStaff() == 0) {
            long a = admins.createActiveStaff(admins.systemAdminId(), "t1@example.com", "시험1", null, "SUPER", "test-admin-password-1234");
            admins.createActiveStaff(a, "t2@example.com", "시험2", null, "SUPER", "test-admin-password-1234");
        }
        List<Long> staff = jdbc.queryForList("""
                SELECT a.admin_id FROM admin a JOIN admin_role r ON r.role_id = a.role_id
                 WHERE a.status = 'ADMIN_STATUS.ACTIVE' AND r.role_code = 'SUPER' ORDER BY a.admin_id LIMIT 2""", Long.class);
        if (staff.size() < 2) {   // 다른 테스트가 데모 관리자1을 "첫 로그인 대기"로 바꿔 두었을 수 있어요
            long extra = admins.createActiveStaff(staff.get(0), "c" + System.nanoTime() % 100000 + "@example.com", "시험3", null, "SUPER",
                    "test-admin-password-1234");
            staff = List.of(staff.get(0), extra);
        }
        writer = staff.get(0);
        approver = staff.get(1);
        tag = "C" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
        long top = products.createCategory(writer, null, "TOP-" + tag, "상의 " + tag, 1);
        long leaf = products.createCategory(writer, top, "TOP-TS-" + tag, "반팔티 " + tag, 1);
        long sizeGroup = products.createSizeGroup(writer, "알파벳 " + tag, List.of(new SizeDef("M", "M"), new SizeDef("L", "L")));
        String colorCode = ("B" + tag).substring(0, Math.min(10, tag.length() + 1));
        long black = products.createColor(writer, colorCode, "블랙", "#111111", "블랙", 1);
        long warehouse = inventory.createWarehouse(writer, ("W" + tag).substring(0, Math.min(20, tag.length() + 1)), "창고", "12345", "경기도 시험시 1");

        long open = product("P-" + tag, leaf, sizeGroup, black, warehouse);
        products.openSale(writer, open, null);
        product("D-" + tag, leaf, sizeGroup, black, warehouse);   // 판매 시작 안 함
        skuM = "P-" + tag + "-" + colorCode + "-M";
        skuL = "P-" + tag + "-" + colorCode + "-L";
        draftSku = "D-" + tag + "-" + colorCode + "-M";
    }

    /** 29,000원, 1회 최대 3개, M 5개 · L 0개 */
    private long product(String code, long leaf, long sizeGroup, long color, long warehouse) {
        long id = products.createProduct(writer, new NewProduct(code, "시험 티셔츠 " + code, leaf, 2026, "SEASON_TERM.SS",
                sizeGroup, "NOTICE_CATEGORY.CLOTHING", "설명", 3, null));
        long pc = products.addColor(writer, id, color);
        List<Long> skus = products.addSkusForAllSizes(writer, id, pc);
        products.addMedia(writer, id, pc, "https://images.example.com/" + code + ".jpg", "블랙 티셔츠");
        for (long sizeId : jdbc.queryForList("SELECT size_id FROM size WHERE size_group_id = ?", Long.class, sizeGroup)) {
            products.setMeasurement(writer, id, "MEASUREMENT_ITEM.LENGTH", sizeId, new BigDecimal("70.5"));
        }
        products.setNotices(writer, id, Map.of(1, "면 100%", 2, "블랙", 3, "M, L", 4, "시험상사", 5, "대한민국",
                6, "찬물 손세탁", 7, "2026-03", 8, "관련 법 및 소비자분쟁해결기준에 따름", 9, "고객센터 1588-0000"));
        LocalDateTime start = jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class);
        products.createPriceDraft(writer, id, start, 29000, "첫 출시");
        products.confirmPrice(approver, id, start);
        inventory.receiveOpeningStock(writer, warehouse, Map.of(skus.get(0), 5));
        return id;
    }

    private long member(String loginId) {
        String email = loginId + "@example.com";
        var code = accounts.requestSignupCode(email);
        return accounts.completeSignup(code.verificationId(), code.code(), new SignupForm(email, "장바구", LocalDate.of(1993, 2, 2),
                "010-0555-6666", LoginType.OWN, loginId, PW, null, false, null)).memberId();
    }

    private TestBrowser loggedIn() throws Exception {
        String id = "ct" + SEQ.incrementAndGet() + System.nanoTime() % 100000;
        member(id);
        TestBrowser b = new TestBrowser(port);
        assertThat(b.post("/api/auth/login", "{\"loginId\":\"" + id + "\",\"password\":\"" + PW + "\",\"remember\":false}").statusCode())
                .isEqualTo(200);
        return b;
    }

    @Test
    void 담기는_판매_중이고_재고_안에서만_되고_같은_사이즈는_수량이_늘어난다() throws Exception {
        TestBrowser guest = new TestBrowser(port);
        assertThat(guest.get("/api/cart").statusCode()).isEqualTo(401);   // 회원 장바구니는 로그인 필요

        TestBrowser b = loggedIn();
        String add = "/api/cart/items";
        var r = b.post(add, "{\"skuCode\":\"" + skuM + "\",\"quantity\":2}");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("\"quantity\":2").contains("\"selectedTotal\":58000").contains("\"state\":\"OK\"");
        assertThat(r.body()).contains("\"lineTotal\":58000");   // 줄 금액도 응답에 있어야 화면이 보여 줘요

        assertThat(b.post(add, "{\"skuCode\":\"" + skuM + "\",\"quantity\":4}").body()).contains("재고가 5개 남았어요").contains("이미 2개");
        assertThat(b.post(add, "{\"skuCode\":\"" + skuL + "\",\"quantity\":1}").body()).contains("품절");
        assertThat(b.post(add, "{\"skuCode\":\"" + draftSku + "\",\"quantity\":1}").body()).contains("판매 중인 상품이 아니에요");
        assertThat(b.post(add, "{\"skuCode\":\"" + skuM + "\",\"quantity\":0}").body()).contains("1~99");
        assertThat(b.post(add, "{\"skuCode\":\"" + skuM + "\",\"quantity\":100}").body()).contains("1~99");

        // 같은 SKU를 다시 담으면 줄이 늘지 않고 수량만 2 → 4. 1회 최대 3개를 넘어서 합계에서 빠지고 안내가 나와요
        var four = b.post(add, "{\"skuCode\":\"" + skuM + "\",\"quantity\":2}").body();
        assertThat(four).contains("\"quantity\":4").contains("OVER_LIMIT").contains("한 번에 3개까지").contains("\"selectedTotal\":0");
        assertThat(four.split("\"skuCode\"").length - 1).isEqualTo(1);
    }

    @Test
    void 수량_선택_빼기는_자기_장바구니에서만_되고_합계는_선택한_줄만_센다() throws Exception {
        TestBrowser b = loggedIn();
        b.post("/api/cart/items", "{\"skuCode\":\"" + skuM + "\",\"quantity\":1}");
        String one = "/api/cart/items/" + skuM;
        assertThat(b.post(one, "{\"quantity\":3}").body()).contains("\"selectedTotal\":87000");
        assertThat(b.post(one, "{\"quantity\":6}").body()).contains("재고가 5개");
        assertThat(b.post(one, "{\"selected\":false}").body()).contains("\"selectedTotal\":0").contains("\"selectedCount\":0");
        assertThat(b.post("/api/cart/selection", "{\"selected\":true}").body()).contains("\"selectedTotal\":87000");
        assertThat(b.post("/api/cart/items/" + skuL, "{\"quantity\":1}").body()).contains("장바구니에 없는 상품");

        // 다른 회원은 내 장바구니를 볼 수도, 바꿀 수도 없어요 (주소에 회원번호가 없고 쿠키로만 정해져요)
        TestBrowser other = loggedIn();
        assertThat(other.get("/api/cart").body()).contains("\"lines\":[]");
        assertThat(other.post(one, "{\"quantity\":1}").body()).contains("장바구니에 없는 상품");

        assertThat(b.post("/api/cart/remove", "{\"skuCodes\":[\"" + skuM + "\"]}").body()).contains("\"lines\":[]");
    }

    @Test
    void 비회원_장바구니는_지금_가격과_재고로_보여_주고_로그인하면_합친다() throws Exception {
        TestBrowser guest = new TestBrowser(port);
        String items = "{\"items\":[{\"skuCode\":\"" + skuM + "\",\"quantity\":9},{\"skuCode\":\"" + skuL + "\",\"quantity\":1},"
                + "{\"skuCode\":\"" + draftSku + "\",\"quantity\":1},{\"skuCode\":\"NO-SUCH-SKU\",\"quantity\":1}]}";
        var preview = guest.post("/api/cart/preview", items);
        assertThat(preview.statusCode()).isEqualTo(200);
        assertThat(preview.body()).contains("LOW_STOCK").contains("SOLD_OUT").contains("UNAVAILABLE").doesNotContain("NO-SUCH-SKU");

        TestBrowser b = loggedIn();
        b.post("/api/cart/items", "{\"skuCode\":\"" + skuM + "\",\"quantity\":1}");
        var merged = b.post("/api/cart/merge", items).body();
        assertThat(merged).contains("\"merged\":1").contains("\"quantity\":5");   // 1 + 9 → 재고 5개까지만
        assertThat(merged).contains(skuL + ": 판매가 끝났거나 품절").contains(draftSku + ": 판매가 끝났거나 품절");
    }

    @Test
    void 판매가_끝나거나_품절되면_장바구니에_남아도_주문_합계에서_빠지고_30일_지나면_지워진다() throws Exception {
        long m = member("cz" + SEQ.incrementAndGet() + System.nanoTime() % 100000);
        cart.add(m, skuM, 2);
        // 담은 뒤 재고가 1개로 줄면: 줄은 남고 "재고가 1개 남았어요"
        var view = cart.preview(List.of(new Item(skuM, 2, true)));
        assertThat(view.lines().get(0).state()).isEqualTo(LineState.OK);
        assertThat(cart.preview(List.of(new Item(skuM, 6, true))).lines().get(0).state()).isEqualTo(LineState.LOW_STOCK);

        jdbc.update("UPDATE cart_item c JOIN sku k ON k.sku_id = c.sku_id SET c.last_added_at = NOW(3) - INTERVAL 31 DAY "
                + "WHERE c.member_id = ? AND k.sku_code = ?", m, skuM);
        assertThat(cart.view(m).lines()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cart_item WHERE member_id = ?", Long.class, m)).isZero();
    }
}
