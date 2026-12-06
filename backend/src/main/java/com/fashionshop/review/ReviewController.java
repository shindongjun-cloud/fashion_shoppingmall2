package com.fashionshop.review;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;
import com.fashionshop.common.error.BusinessRuleException;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.order.AdminShippingService;
import com.fashionshop.review.ReviewService.AdminPage;
import com.fashionshop.review.ReviewService.MyReview;
import com.fashionshop.review.ReviewService.ProductReviews;
import com.fashionshop.review.ReviewService.ReviewForm;
import com.fashionshop.review.ReviewService.Writable;

import tools.jackson.databind.json.JsonMapper;

/** 리뷰 API: 상품 리뷰(누구나), 내 리뷰 쓰기·고치기·지우기, 관리자 리뷰 관리 */
@RestController
public class ReviewController {

    private final ReviewService reviews;
    private final JsonMapper json;

    public ReviewController(ReviewService reviews, JsonMapper json) {
        this.reviews = reviews;
        this.json = json;
    }

    @GetMapping("/api/products/{code}/reviews")
    public ProductReviews product(@PathVariable String code, @RequestParam(defaultValue = "") String sort,
                                  @RequestParam(defaultValue = "false") boolean photo, @RequestParam(defaultValue = "1") int page) {
        return reviews.forProduct(code, sort, photo, page);
    }

    @GetMapping("/api/reviews/images/{file}")
    public ResponseEntity<byte[]> image(@PathVariable String file) {
        byte[] b = reviews.image(file);
        MediaType type = switch (ReviewService.ext(b)) {
            case "png" -> MediaType.IMAGE_PNG;
            case "webp" -> MediaType.parseMediaType("image/webp");
            default -> MediaType.IMAGE_JPEG;
        };
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(7))).body(b);
    }

    @GetMapping("/api/me/reviews")
    public List<MyReview> mine(@AuthenticationPrincipal CustomerPrincipal me) {
        return reviews.mine(me.memberId());
    }

    @GetMapping("/api/me/reviews/writable")
    public List<Writable> writable(@AuthenticationPrincipal CustomerPrincipal me) {
        return reviews.writable(me.memberId());
    }

    public record Created(long reviewId) {
    }

    /** 리뷰 쓰기: form = 내용(JSON 문자열), photos = 사진 0~5장 */
    @PostMapping(value = "/api/me/reviews", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Created write(@AuthenticationPrincipal CustomerPrincipal me, @RequestParam("form") String form,
                         @RequestPart(name = "photos", required = false) List<MultipartFile> photos) throws IOException {
        ReviewForm f;
        try {
            f = json.readValue(form, ReviewForm.class);
        } catch (RuntimeException e) {
            throw new BusinessRuleException("리뷰 내용을 읽지 못했어요");
        }
        return new Created(reviews.write(me.memberId(), f, bytes(photos)));
    }

    public record EditForm(int rating, String sizeFeel, String content, List<Integer> removeSeqs) {
    }

    @PostMapping(value = "/api/me/reviews/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void edit(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable long id, @RequestParam("form") String form,
                     @RequestPart(name = "photos", required = false) List<MultipartFile> photos) throws IOException {
        EditForm f;
        try {
            f = json.readValue(form, EditForm.class);
        } catch (RuntimeException e) {
            throw new BusinessRuleException("리뷰 내용을 읽지 못했어요");
        }
        reviews.edit(me.memberId(), id, f.rating(), f.sizeFeel(), f.content(), f.removeSeqs(), bytes(photos));
    }

    @PostMapping("/api/me/reviews/{id}/delete")
    public void delete(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable long id) {
        reviews.delete(me.memberId(), id);
    }

    // ---------------------------------------------------------------- 관리자

    @GetMapping("/api/admin/reviews")
    public AdminPage adminList(@AuthenticationPrincipal ActiveAdmin a, @RequestParam(defaultValue = "ALL") String status,
                               @RequestParam(required = false) Integer rating, @RequestParam(defaultValue = "false") boolean photo,
                               @RequestParam(defaultValue = "false") boolean unanswered, @RequestParam(defaultValue = "") String keyword,
                               @RequestParam(defaultValue = "1") int page) {
        return reviews.adminList(a, status, rating, photo, unanswered, keyword, page);
    }

    public record HideRequest(String reason) {
    }

    @PostMapping("/api/admin/reviews/{id}/hide")
    public void hide(@AuthenticationPrincipal ActiveAdmin a, @PathVariable long id, @RequestBody HideRequest r) {
        reviews.hide(a, id, r.reason());
    }

    @PostMapping("/api/admin/reviews/{id}/unhide")
    public void unhide(@AuthenticationPrincipal ActiveAdmin a, @PathVariable long id) {
        reviews.unhide(a, id);
    }

    public record ReplyRequest(String content) {
    }

    @PostMapping("/api/admin/reviews/{id}/reply")
    public void reply(@AuthenticationPrincipal ActiveAdmin a, @PathVariable long id, @RequestBody ReplyRequest r) {
        reviews.reply(a, id, r.content());
    }

    private static List<byte[]> bytes(List<MultipartFile> photos) throws IOException {
        List<byte[]> out = new ArrayList<>();
        if (photos == null) return out;
        for (MultipartFile f : photos) {
            if (f.isEmpty()) continue;
            if (f.getSize() > AdminShippingService.MAX_PHOTO_BYTES) throw new BusinessRuleException("사진은 10MB까지 올릴 수 있어요");
            out.add(f.getBytes());
        }
        return out;
    }
}
