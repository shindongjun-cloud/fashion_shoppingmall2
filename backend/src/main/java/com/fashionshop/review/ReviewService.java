package com.fashionshop.review;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.db.DbSession;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.order.AdminShippingService;

/**
 * 리뷰 (축소 설계 11-review, RV-01~22).
 * - 쓸 수 있는 사람: 그 주문의 회원. 그 상품 줄 하나 이상이 배송 완료·구매 확정·교환 완료이고, 진행 중 클레임이 없을 때 (RV-04)
 * - 한 주문 × 한 상품 = 리뷰 1개 (RV-01). 대표 줄 = 확정된 줄이 있으면 그 줄
 * - 적립: 글 100P / 사진 500P. 대표 줄이 구매 확정이면 바로, 아니면 구매 확정 때 T3이 확정 (RV-13)
 * - 숨김·삭제 때 적립: 확정 전이면 취소, 확정 뒤 욕설·광고 숨김·작성자 삭제면 회수(부족은 면제), 개인정보 숨김은 유지 (RV-15)
 */
@Service
public class ReviewService {

    public static final long TEXT_POINT = 100;
    public static final long PHOTO_POINT = 500;
    static final int MAX_PHOTOS = 5;
    static final String ADMIN_ROLES = com.fashionshop.admin.AdminPermissions.REVIEW_MANAGE;
    /** 리뷰를 쓸 수 있는 물건 상태 */
    static final String DONE_ITEM = "('ORDER_ITEM_STATUS.DELIVERED', 'ORDER_ITEM_STATUS.CONFIRMED', 'ORDER_ITEM_STATUS.EXCHANGED')";
    /** 진행 중 클레임 (oi = order_item) */
    static final String OPEN_CLAIM = """
            EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = oi.order_id AND ci.order_item_seq = oi.order_item_seq
                     AND ci.status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.EXCHANGED', 'CLAIM_ITEM_STATUS.SENT_BACK'))""";

    private final JdbcClient jdbc;
    private final DbSession session;
    private final Path photoDir;
    private com.fashionshop.customer.MemberNotifier notifier;

    /** 리뷰 답변·숨김 알림 (회원 알림). 생성자 대신 주입: 테스트에서 new ReviewService(...)를 쓰는 곳이 있어서 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNotifier(com.fashionshop.customer.MemberNotifier notifier) {
        this.notifier = notifier;
    }

    /** 리뷰 쓴 회원에게 알림을 "대기"로 남겨요 */
    private void notice(long reviewId, String template, String related, String by) {
        if (notifier == null) return;
        var r = jdbc.sql("SELECT member_id, order_id FROM review WHERE review_id = ?").param(reviewId).query().singleRow();
        notifier.record(((Number) r.get("member_id")).longValue(), template, ((Number) r.get("order_id")).longValue(), null, related, by);
    }

    public ReviewService(JdbcClient jdbc, DbSession session, @Value("${shop.review.photo-dir:data/review-photos}") String photoDir) {
        this.jdbc = jdbc;
        this.session = session;
        this.photoDir = Path.of(photoDir).toAbsolutePath();
    }

    // ================================================================ 고객: 쓸 수 있는 리뷰

    public record Writable(String orderNo, String productCode, String productName, String option, String imageUrl, LocalDateTime deliveredAt) {
    }

    @Transactional(readOnly = true)
    public List<Writable> writable(long memberId) {
        return jdbc.sql("""
                SELECT o.order_no, oi.product_code, MAX(oi.product_name) AS name, MIN(CONCAT(oi.color_name, ' / ', oi.size_name)) AS opt,
                       MAX(oi.image_url) AS img, MAX(oi.delivered_at) AS delivered
                  FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                 WHERE o.customer_id = ? AND o.orderer_type = 'CUSTOMER_TYPE.MEMBER' AND oi.status IN %s
                   AND NOT EXISTS (SELECT 1 FROM review r WHERE r.order_id = oi.order_id AND r.product_id = oi.product_id)
                   AND NOT EXISTS (SELECT 1 FROM order_item x WHERE x.order_id = oi.order_id AND x.product_id = oi.product_id
                                    AND EXISTS (SELECT 1 FROM claim_item ci WHERE ci.order_id = x.order_id AND ci.order_item_seq = x.order_item_seq
                                     AND ci.status NOT IN ('CLAIM_ITEM_STATUS.REFUNDED', 'CLAIM_ITEM_STATUS.WITHDRAWN', 'CLAIM_ITEM_STATUS.EXCHANGED',
                                                           'CLAIM_ITEM_STATUS.SENT_BACK')))
                 GROUP BY o.order_id, o.order_no, oi.product_id, oi.product_code
                 ORDER BY delivered DESC LIMIT 100""".formatted(DONE_ITEM)).param(memberId)
                .query((rs, i) -> new Writable(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), ts(rs.getTimestamp(6))))
                .list();
    }

    // ================================================================ 고객: 쓰기·고치기·지우기

    public record ReviewForm(String orderNo, String productCode, int rating, String sizeFeel, String content) {
    }

    /** 리뷰 쓰기. 사진은 0~5장. 돌려준 값 = 리뷰 번호 */
    @Transactional
    public long write(long memberId, ReviewForm f, List<byte[]> photos) {
        List<byte[]> pics = photos == null ? List.of() : photos;
        validate(f.rating(), f.sizeFeel(), f.content());
        if (pics.size() > MAX_PHOTOS) throw new BusinessRuleException("사진은 5장까지 올릴 수 있어요");
        // 이 주문의 이 상품 줄 (회원 본인 주문만, 남의 주문이면 "없음"과 같게)
        List<Map<String, Object>> lines = jdbc.sql("""
                SELECT oi.order_id, oi.order_item_seq, oi.product_id, oi.sku_id, oi.status, %s AS open_claim,
                       (SELECT ci.exchange_sku_id FROM claim_item ci WHERE ci.order_id = oi.order_id AND ci.order_item_seq = oi.order_item_seq
                         AND ci.status = 'CLAIM_ITEM_STATUS.EXCHANGED' ORDER BY ci.claim_id DESC LIMIT 1) AS exchanged_sku
                  FROM order_item oi JOIN orders o ON o.order_id = oi.order_id
                 WHERE o.order_no = ? AND o.customer_id = ? AND o.orderer_type = 'CUSTOMER_TYPE.MEMBER' AND oi.product_code = ?
                 ORDER BY oi.order_item_seq FOR UPDATE""".formatted(OPEN_CLAIM)).params(f.orderNo(), memberId, f.productCode())
                .query().listOfRows();
        if (lines.isEmpty()) throw new BusinessRuleException("리뷰를 쓸 수 있는 주문 상품이 아니에요");
        if (lines.stream().anyMatch(l -> truthy(l.get("open_claim")))) throw new BusinessRuleException("교환·반품을 처리하는 중에는 리뷰를 쓸 수 없어요. 처리가 끝나면 써 주세요");
        Map<String, Object> rep = lines.stream().filter(l -> "ORDER_ITEM_STATUS.CONFIRMED".equals(l.get("status"))).findFirst()
                .or(() -> lines.stream().filter(l -> Set.of("ORDER_ITEM_STATUS.DELIVERED", "ORDER_ITEM_STATUS.EXCHANGED").contains(l.get("status"))).findFirst())
                .orElseThrow(() -> new BusinessRuleException("배송 완료된 뒤에 리뷰를 쓸 수 있어요"));
        long orderId = num(rep, "order_id");
        int seq = (int) num(rep, "order_item_seq");
        long sku = rep.get("exchanged_sku") != null ? num(rep, "exchanged_sku") : num(rep, "sku_id");
        String by = "CUSTOMER:" + memberId;
        List<String> files = new ArrayList<>();
        try {
            for (byte[] p : pics) files.add(save(p));
        } catch (RuntimeException e) {
            files.forEach(this::deleteFile);
            throw e;
        }
        afterRollback(files);
        try {
            jdbc.sql("""
                    INSERT INTO review (order_id, order_item_seq, product_id, member_id, sku_id, rating, size_feel_type, review_content, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(orderId, seq, rep.get("product_id"), memberId, sku, f.rating(), "SIZE_FEEL_TYPE." + f.sizeFeel(), f.content().strip(), by, by).update();
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("이 주문의 이 상품에는 이미 리뷰를 썼어요");
        }
        long reviewId = jdbc.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        for (int i = 0; i < files.size(); i++) {
            jdbc.sql("INSERT INTO review_image (review_id, image_seq, image_url, created_by, updated_by) VALUES (?, ?, ?, ?, ?)")
                    .params(reviewId, i + 1, "/api/reviews/images/" + files.get(i), by, by).update();
        }
        // 리뷰 적립: 대표 줄이 이미 구매 확정이면 바로 확정(6개월), 아니면 예정 → 구매 확정 때 T3
        long amount = files.isEmpty() ? TEXT_POINT : PHOTO_POINT;
        boolean confirmed = "ORDER_ITEM_STATUS.CONFIRMED".equals(rep.get("status"));
        jdbc.sql("""
                INSERT IGNORE INTO point_earning (member_id, earn_type, earn_amount, order_id, order_item_seq, review_id, status, confirmed_at, expires_at, created_by, updated_by)
                VALUES (?, 'POINT_EARN_TYPE.REVIEW', ?, ?, ?, ?, ?, %s, %s, ?, ?)""".formatted(confirmed ? "NOW(3)" : "NULL",
                confirmed ? "TIMESTAMP(DATE(NOW() + INTERVAL 6 MONTH), '23:59:59')" : "NULL"))
                .params(memberId, amount, orderId, seq, reviewId, confirmed ? "POINT_EARNING_STATUS.CONFIRMED" : "POINT_EARNING_STATUS.PENDING", by, by).update();
        if (confirmed) {
            // INSERT … SELECT FROM point_earning을 쓰면 원장 트리거가 같은 표를 고치려다 1442로 막혀요(V29와 같은 이유) → 값을 먼저 읽어요
            Long earning = jdbc.sql("SELECT point_earning_id FROM point_earning WHERE review_id = ? AND status = 'POINT_EARNING_STATUS.CONFIRMED' AND remaining_amount = 0")
                    .param(reviewId).query(Long.class).optional().orElse(null);
            if (earning != null) {
                jdbc.sql("""
                        INSERT INTO point_ledger (member_id, tx_type, change_point, order_id, point_earning_id, tx_reason, created_by, updated_by)
                        VALUES (?, 'POINT_TX_TYPE.EARN_CONFIRM', ?, ?, ?, '리뷰 적립', ?, ?)""").params(memberId, amount, orderId, earning, by, by).update();
            }
        }
        return reviewId;
    }

    /** 고치기: 별점·사이즈 체감·내용 + 사진 빼기(removeSeqs)·더하기. 확정된 사진 리뷰는 사진을 0장으로 못 고쳐요 (RV-14) */
    @Transactional
    public void edit(long memberId, long reviewId, int rating, String sizeFeel, String content, List<Integer> removeSeqs, List<byte[]> add) {
        Map<String, Object> r = own(memberId, reviewId);
        if (!"REVIEW_STATUS.POSTED".equals(r.get("status"))) throw new BusinessRuleException("게시 중인 리뷰만 고칠 수 있어요");
        validate(rating, sizeFeel, content);
        List<Map<String, Object>> images = jdbc.sql("SELECT image_seq, image_url FROM review_image WHERE review_id = ? ORDER BY image_seq").param(reviewId).query().listOfRows();
        List<Integer> remove = removeSeqs == null ? List.of() : removeSeqs;
        List<byte[]> more = add == null ? List.of() : add;
        long left = images.stream().filter(i -> !remove.contains(((Number) i.get("image_seq")).intValue())).count();
        if (left + more.size() > MAX_PHOTOS) throw new BusinessRuleException("사진은 5장까지예요");
        Long earned = jdbc.sql("SELECT earn_amount FROM point_earning WHERE review_id = ? AND status <> 'POINT_EARNING_STATUS.CANCELED'").param(reviewId)
                .query(Long.class).optional().orElse(null);
        if (earned != null && earned == PHOTO_POINT && left + more.size() == 0) {
            throw new BusinessRuleException("사진 리뷰로 적립금을 받아서 사진을 1장 이상 남겨야 해요");
        }
        String by = "CUSTOMER:" + memberId;
        List<String> added = new ArrayList<>();
        for (byte[] p : more) added.add(save(p));
        afterRollback(added);
        for (var i : images) {
            if (!remove.contains(((Number) i.get("image_seq")).intValue())) continue;
            deleteAfterCommit((String) i.get("image_url"));
        }
        // 순번을 1부터 다시 매겨요 (보이는 순서 = 순번)
        List<String> urls = new ArrayList<>(images.stream().filter(i -> !remove.contains(((Number) i.get("image_seq")).intValue()))
                .map(i -> (String) i.get("image_url")).toList());
        added.forEach(f -> urls.add("/api/reviews/images/" + f));
        jdbc.sql("DELETE FROM review_image WHERE review_id = ?").param(reviewId).update();
        for (int i = 0; i < urls.size(); i++) {
            jdbc.sql("INSERT INTO review_image (review_id, image_seq, image_url, created_by, updated_by) VALUES (?, ?, ?, ?, ?)")
                    .params(reviewId, i + 1, urls.get(i), by, by).update();
        }
        jdbc.sql("""
                UPDATE review SET rating = ?, size_feel_type = ?, review_content = ?, review_edited_at = NOW(3), updated_by = ? WHERE review_id = ?""")
                .params(rating, "SIZE_FEEL_TYPE." + sizeFeel, content.strip(), by, reviewId).update();
    }

    /** 작성자 삭제: 내용·사진을 지우고 적립은 취소(확정 전) 또는 회수(확정 뒤, 부족 면제) */
    @Transactional
    public void delete(long memberId, long reviewId) {
        Map<String, Object> r = own(memberId, reviewId);
        if ("REVIEW_STATUS.DELETED".equals(r.get("status"))) throw new BusinessRuleException("이미 지운 리뷰예요");
        String by = "CUSTOMER:" + memberId;
        for (String url : jdbc.sql("SELECT image_url FROM review_image WHERE review_id = ?").param(reviewId).query(String.class).list()) deleteAfterCommit(url);
        jdbc.sql("DELETE FROM review_image WHERE review_id = ?").param(reviewId).update();
        jdbc.sql("""
                UPDATE review SET status = 'REVIEW_STATUS.DELETED', private_reason_type = 'REVIEW_PRIVATE_REASON_TYPE.AUTHOR_DELETE', hidden_by_admin_id = NULL,
                       review_content = NULL, updated_by = ? WHERE review_id = ?""").params(by, reviewId).update();
        takeBackEarning(reviewId, true, by);
    }

    public record MyReview(long reviewId, String orderNo, String productCode, String productName, String option, int rating, String sizeFeel,
                           String content, List<String> images, String status, LocalDateTime createdAt, boolean edited, String reply, long point,
                           String pointStatus) {
    }

    @Transactional(readOnly = true)
    public List<MyReview> mine(long memberId) {
        return jdbc.sql("""
                SELECT r.review_id, o.order_no, p.product_code, p.product_name, CONCAT(c.color_name, ' / ', z.size_name) AS opt, r.rating, r.size_feel_type,
                       r.review_content, r.status, r.created_at, r.review_edited_at, r.reply_content,
                       (SELECT GROUP_CONCAT(i.image_url ORDER BY i.image_seq SEPARATOR '\\n') FROM review_image i WHERE i.review_id = r.review_id) AS imgs,
                       e.earn_amount, e.status AS earn_status
                  FROM review r JOIN orders o ON o.order_id = r.order_id JOIN product p ON p.product_id = r.product_id
                  JOIN sku k ON k.sku_id = r.sku_id JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id
                  JOIN size z ON z.size_id = k.size_id LEFT JOIN point_earning e ON e.review_id = r.review_id
                 WHERE r.member_id = ? AND r.status <> 'REVIEW_STATUS.DELETED' ORDER BY r.review_id DESC""").param(memberId)
                .query((rs, i) -> new MyReview(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6),
                        code(rs.getString(7)), rs.getString(8), split(rs.getString(13)), code(rs.getString(9)), ts(rs.getTimestamp(10)), rs.getTimestamp(11) != null,
                        rs.getString(12), rs.getLong(14), code(rs.getString(15))))
                .list();
    }

    // ================================================================ 상품 화면 (누구나)

    public record PublicReview(long reviewId, String writer, int rating, String sizeFeel, String option, String content, List<String> images,
                               LocalDateTime createdAt, boolean edited, String reply, LocalDateTime repliedAt) {
    }

    public record ProductReviews(long count, double average, Map<String, Long> sizeFeel, Map<Integer, Long> stars, List<PublicReview> items, int page,
                                 int totalPages) {
    }

    @Transactional(readOnly = true)
    public ProductReviews forProduct(String productCode, String sort, boolean photoOnly, int page) {
        Long productId = jdbc.sql("SELECT product_id FROM product WHERE product_code = ?").param(productCode).query(Long.class).optional().orElse(null);
        if (productId == null) return new ProductReviews(0, 0, Map.of(), Map.of(), List.of(), 1, 1);
        Map<String, Object> s = jdbc.sql("""
                SELECT COUNT(*) AS n, IFNULL(AVG(rating), 0) AS avg_rating,
                       SUM(size_feel_type = 'SIZE_FEEL_TYPE.SMALL') AS small, SUM(size_feel_type = 'SIZE_FEEL_TYPE.TRUE_TO_SIZE') AS fit,
                       SUM(size_feel_type = 'SIZE_FEEL_TYPE.LARGE') AS large,
                       SUM(rating = 5) AS s5, SUM(rating = 4) AS s4, SUM(rating = 3) AS s3, SUM(rating = 2) AS s2, SUM(rating = 1) AS s1
                  FROM review WHERE product_id = ? AND status = 'REVIEW_STATUS.POSTED'""").param(productId).query().singleRow();
        long n = num(s, "n");
        String where = "r.product_id = ? AND r.status = 'REVIEW_STATUS.POSTED'" + (photoOnly ? " AND EXISTS (SELECT 1 FROM review_image i WHERE i.review_id = r.review_id)" : "");
        long filtered = photoOnly ? jdbc.sql("SELECT COUNT(*) FROM review r WHERE " + where).param(productId).query(Long.class).single() : n;
        String order = switch (sort == null ? "" : sort) {
            case "RATING_HIGH" -> "r.rating DESC, r.review_id DESC";
            case "RATING_LOW" -> "r.rating, r.review_id DESC";
            default -> "r.review_id DESC";
        };
        int size = 10;
        int safePage = Math.max(1, page);
        List<PublicReview> items = jdbc.sql("""
                SELECT r.review_id, cp.name_masked, r.rating, r.size_feel_type, CONCAT(c.color_name, ' / ', z.size_name), r.review_content,
                       (SELECT GROUP_CONCAT(i.image_url ORDER BY i.image_seq SEPARATOR '\\n') FROM review_image i WHERE i.review_id = r.review_id),
                       r.created_at, r.review_edited_at, r.reply_content, r.replied_at
                  FROM review r LEFT JOIN customer_privacy cp ON cp.customer_id = r.member_id
                  JOIN sku k ON k.sku_id = r.sku_id JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id
                  JOIN size z ON z.size_id = k.size_id
                 WHERE """ + " " + where + " ORDER BY " + order + " LIMIT ? OFFSET ?").params(productId, size, (safePage - 1) * size)
                .query((rs, i) -> new PublicReview(rs.getLong(1), rs.getString(2) == null ? "회원" : rs.getString(2), rs.getInt(3), code(rs.getString(4)),
                        rs.getString(5), rs.getString(6), split(rs.getString(7)), ts(rs.getTimestamp(8)), rs.getTimestamp(9) != null, rs.getString(10),
                        ts(rs.getTimestamp(11))))
                .list();
        Map<String, Long> feel = new java.util.LinkedHashMap<>();
        feel.put("SMALL", num(s, "small"));
        feel.put("TRUE_TO_SIZE", num(s, "fit"));
        feel.put("LARGE", num(s, "large"));
        Map<Integer, Long> stars = new java.util.LinkedHashMap<>();
        for (int k = 5; k >= 1; k--) stars.put(k, num(s, "s" + k));
        double avg = ((Number) s.get("avg_rating")).doubleValue();
        return new ProductReviews(n, Math.round(avg * 10) / 10.0, feel, stars, items, safePage, (int) Math.max(1, (filtered + size - 1) / size));
    }

    // ================================================================ 관리자

    public record AdminReview(long reviewId, String productCode, String productName, String option, long memberId, String memberName, String orderNo,
                              int rating, String sizeFeel, String content, List<String> images, String status, String privateReason,
                              LocalDateTime createdAt, boolean edited, String reply, String replyBy, LocalDateTime repliedAt, long point, String pointStatus) {
    }

    public record AdminPage(List<AdminReview> items, int page, int totalPages, long total, Map<String, Long> counts) {
    }

    @Transactional(readOnly = true)
    public AdminPage adminList(ActiveAdmin admin, String status, Integer rating, boolean photoOnly, boolean unanswered, String keyword, int page) {
        require(admin);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            where.append(" AND r.status = ?");
            params.add("REVIEW_STATUS." + status);
        }
        if (rating != null) {
            where.append(" AND r.rating = ?");
            params.add(rating);
        }
        if (photoOnly) where.append(" AND EXISTS (SELECT 1 FROM review_image i WHERE i.review_id = r.review_id)");
        if (unanswered) where.append(" AND r.reply_content IS NULL AND r.status = 'REVIEW_STATUS.POSTED'");
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (p.product_name LIKE ? OR p.product_code LIKE ? OR o.order_no = ?)");
            params.add("%" + keyword.strip() + "%");
            params.add(keyword.strip().toUpperCase() + "%");
            params.add(keyword.strip());
        }
        String from = """
                  FROM review r JOIN product p ON p.product_id = r.product_id JOIN orders o ON o.order_id = r.order_id
                  LEFT JOIN customer_privacy cp ON cp.customer_id = r.member_id
                  JOIN sku k ON k.sku_id = r.sku_id JOIN product_color pc ON pc.product_color_id = k.product_color_id JOIN color c ON c.color_id = pc.color_id
                  JOIN size z ON z.size_id = k.size_id LEFT JOIN point_earning e ON e.review_id = r.review_id LEFT JOIN admin ra ON ra.admin_id = r.reply_admin_id
                """;
        long total = jdbc.sql("SELECT COUNT(*)" + from + where).params(params).query(Long.class).single();
        int size = 20;
        int safePage = Math.max(1, page);
        List<Object> pp = new ArrayList<>(params);
        pp.add(size);
        pp.add((safePage - 1) * size);
        List<AdminReview> items = jdbc.sql("""
                SELECT r.review_id, p.product_code, p.product_name, CONCAT(c.color_name, ' / ', z.size_name), r.member_id, cp.name_masked, o.order_no,
                       r.rating, r.size_feel_type, r.review_content,
                       (SELECT GROUP_CONCAT(i.image_url ORDER BY i.image_seq SEPARATOR '\\n') FROM review_image i WHERE i.review_id = r.review_id),
                       r.status, r.private_reason_type, r.created_at, r.review_edited_at, r.reply_content, ra.admin_name, r.replied_at, e.earn_amount, e.status
                """ + from + where + " ORDER BY r.review_id DESC LIMIT ? OFFSET ?").params(pp)
                .query((rs, i) -> new AdminReview(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6),
                        rs.getString(7), rs.getInt(8), code(rs.getString(9)), rs.getString(10), split(rs.getString(11)), code(rs.getString(12)),
                        code(rs.getString(13)), ts(rs.getTimestamp(14)), rs.getTimestamp(15) != null, rs.getString(16), rs.getString(17),
                        ts(rs.getTimestamp(18)), rs.getLong(19), code(rs.getString(20))))
                .list();
        Map<String, Long> counts = new java.util.LinkedHashMap<>();
        for (var c : jdbc.sql("SELECT status, COUNT(*) AS n FROM review GROUP BY status").query().listOfRows()) counts.put(code((String) c.get("status")), num(c, "n"));
        counts.put("UNANSWERED", jdbc.sql("SELECT COUNT(*) FROM review WHERE status = 'REVIEW_STATUS.POSTED' AND reply_content IS NULL").query(Long.class).single());
        return new AdminPage(items, safePage, (int) Math.max(1, (total + size - 1) / size), total, counts);
    }

    /** 숨김: 공개한 삭제 기준(욕설·광고·개인정보 노출) 안에서만 (RV-20, 검증 필요) */
    @Transactional
    public void hide(ActiveAdmin admin, long reviewId, String reason) {
        require(admin);
        if (!Set.of("ABUSE", "AD", "PRIVACY").contains(reason)) throw new BusinessRuleException("숨김 사유를 골라 주세요 (욕설·비방 / 광고 / 개인정보 노출)");
        String by = actor(admin);
        int n = jdbc.sql("""
                UPDATE review SET status = 'REVIEW_STATUS.HIDDEN', private_reason_type = ?, hidden_by_admin_id = ?, updated_by = ?
                 WHERE review_id = ? AND status = 'REVIEW_STATUS.POSTED'""").params("REVIEW_PRIVATE_REASON_TYPE." + reason, admin.adminId(), by, reviewId).update();
        if (n == 0) throw new BusinessRuleException("게시 중인 리뷰만 숨길 수 있어요");
        // 개인정보 노출 숨김은 고객 잘못이 아니라 적립 유지 (D2)
        if (!"PRIVACY".equals(reason)) takeBackEarning(reviewId, true, by);
        notice(reviewId, "REVIEW_HIDDEN", switch (reason) { case "ABUSE" -> "욕설·비방"; case "AD" -> "광고"; default -> "개인정보 노출"; }, by);
    }

    /** 숨김 해제 (이의 제기 RV-21). 회수한 적립은 다시 주지 않아요. 반품 완료 숨김은 못 풀어요 */
    @Transactional
    public void unhide(ActiveAdmin admin, long reviewId) {
        require(admin);
        int n = jdbc.sql("""
                UPDATE review SET status = 'REVIEW_STATUS.POSTED', private_reason_type = NULL, hidden_by_admin_id = NULL, updated_by = ?
                 WHERE review_id = ? AND status = 'REVIEW_STATUS.HIDDEN' AND private_reason_type <> 'REVIEW_PRIVATE_REASON_TYPE.RETURNED'""")
                .params(actor(admin), reviewId).update();
        if (n == 0) throw new BusinessRuleException("관리자가 숨긴 리뷰만 다시 게시할 수 있어요");
    }

    @Transactional
    public void reply(ActiveAdmin admin, long reviewId, String content) {
        require(admin);
        String text = content == null ? "" : content.strip();
        String by = actor(admin);
        boolean first = jdbc.sql("SELECT reply_content IS NULL FROM review WHERE review_id = ?").param(reviewId).query(Boolean.class).optional().orElse(false);
        int n;
        if (text.isEmpty()) {
            n = jdbc.sql("UPDATE review SET reply_content = NULL, reply_admin_id = NULL, replied_at = NULL, updated_by = ? WHERE review_id = ?")
                    .params(by, reviewId).update();
        } else {
            if (text.length() > 2000) throw new BusinessRuleException("답변은 2,000자까지예요");
            n = jdbc.sql("""
                    UPDATE review SET reply_content = ?, reply_admin_id = ?, replied_at = NOW(3), updated_by = ? WHERE review_id = ? AND status <> 'REVIEW_STATUS.DELETED'""")
                    .params(text, admin.adminId(), by, reviewId).update();
        }
        if (n == 0) throw new BusinessRuleException("리뷰를 찾을 수 없어요");
        if (!text.isEmpty() && first) notice(reviewId, "REVIEW_REPLIED", null, by);   // 처음 답변할 때만 알려요(고칠 때는 다시 안 보내요)
    }

    // ================================================================ 반품 완료 (환불 쓰기 함수가 불러요, RV-12)

    /** 그 주문의 그 상품 줄이 모두 반품 완료면 리뷰 숨김(반품 완료, 시스템) */
    /**
     * 부분 반품 (반품 완료 처리 "전에" 불러요): 리뷰의 대표 줄이 나가는데 같은 상품의 다른 줄이 남으면 대표 줄을 그 줄로 옮겨요(구매 확정된 줄 우선).
     * T3이 반품 완료된 줄의 적립 예정을 취소하므로 적립 예정도 같이 옮기고, 옮긴 줄이 이미 구매 확정이면 리뷰 적립을 바로 확정해요.
     * 남는 줄이 없으면 그대로 둬요 → 반품 완료 뒤 onItemsReturned가 숨기고 T3이 적립 예정을 취소해요
     */
    public void beforeItemsReturned(long orderId, List<Integer> leaving, String by) {
        if (leaving.isEmpty()) return;
        String in = String.join(",", leaving.stream().map(String::valueOf).toList());
        List<Map<String, Object>> rs = jdbc.sql("""
                SELECT review_id, member_id, product_id, status FROM review
                 WHERE order_id = ? AND status <> 'REVIEW_STATUS.DELETED' AND order_item_seq IN (""" + in + ") FOR UPDATE").param(orderId).query().listOfRows();
        for (var r : rs) {
            Map<String, Object> to = jdbc.sql("""
                    SELECT order_item_seq, sku_id, status FROM order_item
                     WHERE order_id = ? AND product_id = ? AND status NOT IN ('ORDER_ITEM_STATUS.CANCELED', 'ORDER_ITEM_STATUS.RETURNED')
                       AND order_item_seq NOT IN (""" + in + """
                    )
                     ORDER BY status = 'ORDER_ITEM_STATUS.CONFIRMED' DESC, order_item_seq LIMIT 1""")
                    .params(orderId, r.get("product_id")).query().listOfRows().stream().findFirst().orElse(null);
            if (to == null) continue;
            long reviewId = num(r, "review_id");
            jdbc.sql("UPDATE review SET order_item_seq = ?, sku_id = ?, updated_by = ? WHERE review_id = ?")
                    .params(to.get("order_item_seq"), to.get("sku_id"), by, reviewId).update();
            jdbc.sql("UPDATE point_earning SET order_item_seq = ?, updated_by = ? WHERE review_id = ? AND status = 'POINT_EARNING_STATUS.PENDING'")
                    .params(to.get("order_item_seq"), by, reviewId).update();
            if ("ORDER_ITEM_STATUS.CONFIRMED".equals(to.get("status")) && "REVIEW_STATUS.POSTED".equals(r.get("status"))) {
                Map<String, Object> e = jdbc.sql("SELECT point_earning_id, earn_amount FROM point_earning WHERE review_id = ? AND status = 'POINT_EARNING_STATUS.PENDING'")
                        .param(reviewId).query().listOfRows().stream().findFirst().orElse(null);
                if (e != null) {
                    jdbc.sql("""
                            UPDATE point_earning SET status = 'POINT_EARNING_STATUS.CONFIRMED', confirmed_at = NOW(3),
                                   expires_at = TIMESTAMP(DATE(NOW() + INTERVAL 6 MONTH), '23:59:59'), updated_by = ? WHERE point_earning_id = ?""")
                            .params(by, e.get("point_earning_id")).update();
                    jdbc.sql("""
                            INSERT INTO point_ledger (member_id, tx_type, change_point, order_id, point_earning_id, tx_reason, created_by, updated_by)
                            VALUES (?, 'POINT_TX_TYPE.EARN_CONFIRM', ?, ?, ?, '리뷰 적립(대표 상품 변경)', ?, ?)""")
                            .params(r.get("member_id"), e.get("earn_amount"), orderId, e.get("point_earning_id"), by, by).update();
                }
            }
        }
    }

    /** 탈퇴 완료(RV-16): 개인정보 파기 전에 리뷰 내용·사진을 지우고 "삭제(탈퇴)". 적립은 회수하지 않아요(탈퇴 소멸로 한 번에, BN-111) */
    public void onWithdraw(long memberId, String by) {
        List<Long> ids = jdbc.sql("SELECT review_id FROM review WHERE member_id = ? AND status <> 'REVIEW_STATUS.DELETED' FOR UPDATE")
                .param(memberId).query(Long.class).list();
        for (long id : ids) {
            for (String url : jdbc.sql("SELECT image_url FROM review_image WHERE review_id = ?").param(id).query(String.class).list()) deleteAfterCommit(url);
            jdbc.sql("DELETE FROM review_image WHERE review_id = ?").param(id).update();
            jdbc.sql("""
                    UPDATE review SET status = 'REVIEW_STATUS.DELETED', private_reason_type = 'REVIEW_PRIVATE_REASON_TYPE.WITHDRAW', hidden_by_admin_id = NULL,
                           review_content = NULL, updated_by = ? WHERE review_id = ?""").params(by, id).update();
        }
    }

    public void onItemsReturned(long orderId, String by) {
        jdbc.sql("""
                UPDATE review r SET r.status = 'REVIEW_STATUS.HIDDEN', r.private_reason_type = 'REVIEW_PRIVATE_REASON_TYPE.RETURNED', r.hidden_by_admin_id = NULL,
                       r.updated_by = ?
                 WHERE r.order_id = ? AND r.status = 'REVIEW_STATUS.POSTED'
                   AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = r.order_id AND oi.product_id = r.product_id
                                    AND oi.status <> 'ORDER_ITEM_STATUS.RETURNED')""").params(by, orderId).update();
    }

    // ================================================================ 적립 되돌리기

    /** 확정 전이면 취소, 확정 뒤면 회수(남은 금액 안에서, 모자라면 면제 WAIVED) */
    private void takeBackEarning(long reviewId, boolean clawback, String by) {
        Map<String, Object> e = jdbc.sql("""
                SELECT point_earning_id, member_id, order_id, earn_amount, remaining_amount, status FROM point_earning WHERE review_id = ? FOR UPDATE""")
                .param(reviewId).query().listOfRows().stream().findFirst().orElse(null);
        if (e == null) return;
        String st = (String) e.get("status");
        if ("POINT_EARNING_STATUS.PENDING".equals(st)) {
            jdbc.sql("UPDATE point_earning SET status = 'POINT_EARNING_STATUS.CANCELED', updated_by = ? WHERE point_earning_id = ?").params(by, e.get("point_earning_id")).update();
            return;
        }
        if (!clawback || !Set.of("POINT_EARNING_STATUS.CONFIRMED", "POINT_EARNING_STATUS.USED_UP").contains(st)) return;
        long member = num(e, "member_id");
        long available = jdbc.sql("SELECT IFNULL(MAX(balance_point - reserved_point), 0) FROM member_point_balance WHERE member_id = ?").param(member)
                .query(Long.class).single();
        long take = Math.min(num(e, "remaining_amount"), available);
        if (take > 0) {
            jdbc.sql("""
                    INSERT INTO point_ledger (member_id, tx_type, change_point, order_id, point_earning_id, tx_reason, created_by, updated_by)
                    VALUES (?, 'POINT_TX_TYPE.CLAWBACK', ?, ?, ?, '리뷰 숨김·삭제 적립 회수', ?, ?)""").params(member, -take, e.get("order_id"), e.get("point_earning_id"), by, by).update();
        }
        long shortfall = num(e, "earn_amount") - take;
        jdbc.sql("""
                UPDATE point_earning SET status = 'POINT_EARNING_STATUS.CLAWED_BACK', clawback_shortfall_amount = ?,
                       clawback_shortfall_type = IF(? > 0, 'CLAWBACK_SHORTFALL_TYPE.WAIVED', NULL), updated_by = ? WHERE point_earning_id = ?""")
                .params(shortfall, shortfall, by, e.get("point_earning_id")).update();
    }

    // ================================================================ 사진 파일

    public byte[] image(String file) {
        if (file == null || !file.matches("[a-f0-9-]{36}\\.(jpg|png|webp)")) throw new BusinessRuleException("사진이 없어요");
        try {
            return Files.readAllBytes(photoDir.resolve(file));
        } catch (IOException e) {
            throw new BusinessRuleException("사진이 없어요");
        }
    }

    private String save(byte[] photo) {
        if (photo == null || photo.length == 0) throw new BusinessRuleException("사진이 비어 있어요");
        if (photo.length > AdminShippingService.MAX_PHOTO_BYTES) throw new BusinessRuleException("사진은 10MB까지 올릴 수 있어요");
        String ext = ext(photo);
        String file = UUID.randomUUID() + "." + ext;
        try {
            Files.createDirectories(photoDir);
            Files.write(photoDir.resolve(file), photo);
        } catch (IOException e) {
            throw new IllegalStateException("사진을 저장하지 못했어요", e);
        }
        return file;
    }

    /** 파일 머리로 형식 확인 (이름·확장자는 믿지 않아요) */
    static String ext(byte[] b) {
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpg";
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
        throw new BusinessRuleException("리뷰 사진은 JPG·PNG·WEBP만 올릴 수 있어요");
    }

    private void deleteFile(String file) {
        try {
            Files.deleteIfExists(photoDir.resolve(file));
        } catch (IOException ignored) {
            // 지우지 못한 파일은 점검 작업이 정리해요
        }
    }

    /** 거래가 되돌려지면 새로 저장한 파일을 지워요 */
    private void afterRollback(List<String> files) {
        if (files.isEmpty() || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) files.forEach(ReviewService.this::deleteFile);
            }
        });
    }

    /** 거래가 끝난 뒤에 파일 삭제 (되돌려지면 파일이 남아 있어야 해서) */
    private void deleteAfterCommit(String url) {
        String file = url.substring(url.lastIndexOf('/') + 1);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteFile(file);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteFile(file);
            }
        });
    }

    // ================================================================ 도우미

    private Map<String, Object> own(long memberId, long reviewId) {
        return jdbc.sql("SELECT review_id, status FROM review WHERE review_id = ? AND member_id = ? FOR UPDATE").params(reviewId, memberId)
                .query().listOfRows().stream().findFirst().orElseThrow(() -> new BusinessRuleException("리뷰를 찾을 수 없어요"));
    }

    private static void validate(int rating, String sizeFeel, String content) {
        List<String> problems = new ArrayList<>();
        if (rating < 1 || rating > 5) problems.add("별점을 골라 주세요");
        if (!Set.of("SMALL", "TRUE_TO_SIZE", "LARGE").contains(sizeFeel)) problems.add("사이즈가 어땠는지 골라 주세요");
        String c = content == null ? "" : content.strip();
        if (c.length() < 10) problems.add("리뷰는 10자 이상 써 주세요");
        if (c.length() > 2000) problems.add("리뷰는 2,000자까지예요");
        if (!problems.isEmpty()) throw new BusinessRuleException(problems);
    }

    private String actor(ActiveAdmin admin) {
        session.set(DbSession.ADMIN_ID, admin.adminId());
        return "ADMIN:" + admin.adminId();
    }

    static void require(ActiveAdmin admin) {
        if (admin == null || !admin.can(ADMIN_ROLES)) throw new BusinessRuleException("리뷰 관리는 최고 관리자·고객센터·마케팅 역할만 할 수 있어요");
    }

    static List<String> split(String s) {
        return s == null || s.isEmpty() ? List.of() : List.of(s.split("\n"));
    }

    static String code(String id) {
        return id == null ? null : id.substring(id.indexOf('.') + 1);
    }

    static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        return ((Number) v).intValue() != 0;
    }

    static LocalDateTime ts(java.sql.Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
