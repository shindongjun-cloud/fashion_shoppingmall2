package com.fashionshop.order;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.common.crypto.CryptoService;
import com.fashionshop.customer.CustomerAccountService;
import com.fashionshop.customer.CustomerAccountService.AddressForm;
import com.fashionshop.customer.CustomerAuthFilter.CustomerPrincipal;
import com.fashionshop.customer.CustomerSessionService;
import com.fashionshop.order.OrderService.Checkout;
import com.fashionshop.order.OrderService.CreateRequest;
import com.fashionshop.order.OrderService.Created;
import com.fashionshop.order.OrderService.OrderDetail;
import com.fashionshop.order.OrderService.OrderListItem;
import com.fashionshop.payment.PaymentService;

import jakarta.servlet.http.HttpServletRequest;

/** 주문서·주문 만들기·내 주문 API (회원만). 주소에는 고객용 주문번호만 써요(내부 번호 안 씀) */
@RestController
public class OrderController {

    private final OrderService orders;
    private final PaymentService payments;
    private final CryptoService crypto;
    private final CustomerAccountService accounts;

    public OrderController(OrderService orders, PaymentService payments, CryptoService crypto, CustomerAccountService accounts) {
        this.orders = orders;
        this.payments = payments;
        this.crypto = crypto;
        this.accounts = accounts;
    }

    /** 배송지 주소록에 추가 (주문서에서 배송지가 없을 때). 돌려준 값 = 새 배송지 순번 */
    public record AddressAdded(int addressSeq) {
    }

    @PostMapping("/api/me/addresses")
    public AddressAdded addAddress(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody AddressForm form) {
        return new AddressAdded(accounts.addAddress(me.memberId(), form));
    }

    /** 주문서 화면 + 토스 위젯 공개 키(공개해도 되는 값). 키 설정이 잘못됐으면 이유를 같이 보내 화면이 결제창 대신 안내를 보여 줘요 */
    public record CheckoutResponse(Checkout checkout, String tossClientKey, String paymentConfigProblem) {
    }

    @GetMapping("/api/checkout")
    public CheckoutResponse checkout(@AuthenticationPrincipal CustomerPrincipal me) {
        return new CheckoutResponse(orders.checkout(me.memberId()), payments.clientKey(), payments.configProblem());
    }

    @PostMapping("/api/orders")
    public Created create(@AuthenticationPrincipal CustomerPrincipal me, @RequestBody CreateRequest req, HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        return orders.create(me.memberId(), req, CustomerSessionService.maskIp(ip), ip == null ? null : crypto.hash("ip:" + ip));
    }

    @GetMapping("/api/orders")
    public List<OrderListItem> list(@AuthenticationPrincipal CustomerPrincipal me) {
        return orders.myOrders(me.memberId());
    }

    /** 마이 페이지 주문 처리 현황 */
    @GetMapping("/api/me/order-summary")
    public OrderService.MySummary summary(@AuthenticationPrincipal CustomerPrincipal me) {
        return orders.mySummary(me.memberId());
    }

    @GetMapping("/api/orders/{orderNo}")
    public OrderDetail detail(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo) {
        return orders.detail(me.memberId(), orderNo);
    }

    @PostMapping("/api/orders/{orderNo}/abandon")
    public void abandon(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo) {
        orders.abandon(me.memberId(), orderNo);
    }

    public record ConfirmResult(int confirmed) {
    }

    /** 고객 구매 확정: 배송 완료된 상품 전부 */
    @PostMapping("/api/orders/{orderNo}/confirm")
    public ConfirmResult confirm(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo) {
        return new ConfirmResult(orders.confirm(me.memberId(), orderNo));
    }

    public record NotReceivedForm(String detail) {
    }

    /** 고객 "못 받았어요" */
    @PostMapping("/api/orders/{orderNo}/not-received")
    public void notReceived(@AuthenticationPrincipal CustomerPrincipal me, @PathVariable String orderNo,
                            @org.springframework.web.bind.annotation.RequestBody(required = false) NotReceivedForm form) {
        orders.reportNotReceived(me.memberId(), orderNo, form == null ? null : form.detail());
    }
}
