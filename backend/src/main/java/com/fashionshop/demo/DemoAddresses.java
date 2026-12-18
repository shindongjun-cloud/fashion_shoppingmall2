package com.fashionshop.demo;

import java.util.Random;

import com.fashionshop.customer.CustomerAccountService.AddressForm;

/**
 * 데모 배송지: 실제 도로 이름 + 무작위 건물 번호·동호수. 우편번호는 지역 앞자리만 맞춘 대략값이에요
 * (실제 주소와 일치하지 않을 수 있어요. 나중에 배송비 시험용으로 제주·도서산간 우편번호도 섞었어요).
 */
final class DemoAddresses {

    private DemoAddresses() {
    }

    /** {도로명 앞부분, 우편번호 시작 범위, 우편번호 끝 범위, 가중치} */
    private static final Object[][] ROADS = {
            {"서울특별시 강남구 테헤란로", 6000, 6299, 9},
            {"서울특별시 마포구 월드컵북로", 3900, 4199, 7},
            {"서울특별시 송파구 올림픽로", 5500, 5899, 7},
            {"서울특별시 관악구 관악로", 8700, 8899, 6},
            {"서울특별시 성동구 왕십리로", 4700, 4899, 5},
            {"서울특별시 노원구 동일로", 1600, 1899, 5},
            {"서울특별시 영등포구 국제금융로", 7200, 7399, 4},
            {"경기도 성남시 분당구 판교역로", 13400, 13699, 6},
            {"경기도 수원시 영통구 광교중앙로", 16500, 16699, 5},
            {"경기도 고양시 일산동구 중앙로", 10300, 10499, 5},
            {"경기도 용인시 수지구 포은대로", 16800, 16999, 4},
            {"경기도 화성시 동탄대로", 18400, 18599, 4},
            {"인천광역시 연수구 컨벤시아대로", 21900, 22099, 4},
            {"부산광역시 해운대구 해운대로", 48000, 48199, 5},
            {"부산광역시 부산진구 중앙대로", 47200, 47399, 3},
            {"대구광역시 수성구 달구벌대로", 42000, 42299, 3},
            {"광주광역시 서구 상무중앙로", 61900, 62099, 2},
            {"대전광역시 유성구 대학로", 34100, 34299, 3},
            {"울산광역시 남구 삼산로", 44600, 44799, 1},
            {"세종특별자치시 한누리대로", 30100, 30199, 1},
            {"강원특별자치도 춘천시 중앙로", 24200, 24399, 1},
            {"충청북도 청주시 상당구 상당로", 28500, 28699, 1},
            {"전북특별자치도 전주시 완산구 팔달로", 54900, 55099, 1},
            {"경상남도 창원시 성산구 중앙대로", 51400, 51599, 1},
            // 제주·도서산간 (나중에 추가 배송비 시험용)
            {"제주특별자치도 제주시 연북로", 63100, 63299, 2},
            {"제주특별자치도 서귀포시 중앙로", 63500, 63699, 1},
            {"인천광역시 옹진군 백령면 백령로", 23100, 23136, 1},
            {"경상북도 울릉군 울릉읍 울릉순환로", 40200, 40240, 1},
    };
    private static final int TOTAL_WEIGHT;

    static {
        int t = 0;
        for (Object[] road : ROADS) t += (int) road[3];
        TOTAL_WEIGHT = t;
    }

    private static final String[] ALIASES = {"집", "회사", "본가", "학교", "작업실"};
    // 주문서 배송 요청 목록(DeliveryRequestSelect)과 같은 글자 + 직접 입력 예시 1개
    private static final String[] REQUESTS = {null, null, null, "부재 시 문 앞에 놓아 주세요.", "부재 시 경비실에 맡겨 주세요.",
            "배송 전에 미리 연락 바랍니다.", "택배함에 보관해 주세요.", "파손 주의 부탁드려요"};
    private static final String[] OTHER_RECIPIENTS = {"김영희", "이정민", "박서윤", "최지훈", "정다은", "강민호"};

    static AddressForm address(Random r, String ownerName, String ownerPhone, int index) {
        int pick = r.nextInt(TOTAL_WEIGHT);
        Object[] road = ROADS[0];
        for (Object[] candidate : ROADS) {
            pick -= (int) candidate[3];
            if (pick < 0) {
                road = candidate;
                break;
            }
        }
        int zipFrom = (int) road[1], zipTo = (int) road[2];
        String zip = String.format("%05d", zipFrom + r.nextInt(zipTo - zipFrom + 1));
        String roadAddress = road[0] + " " + (1 + r.nextInt(400));
        String detail = r.nextDouble() < 0.7
                ? (101 + r.nextInt(12)) + "동 " + (1 + r.nextInt(25)) + "0" + (1 + r.nextInt(4)) + "호"
                : (1 + r.nextInt(5)) + "층";
        // 두 번째 이후 배송지는 가끔 다른 사람(가족·회사 동료)이 받아요
        boolean self = index == 0 || r.nextDouble() < 0.6;
        String recipient = self ? ownerName : OTHER_RECIPIENTS[r.nextInt(OTHER_RECIPIENTS.length)];
        String phone = self ? ownerPhone : String.format("010-0%03d-%04d", r.nextInt(1000), r.nextInt(10000));
        String alias = index == 0 ? "집" : ALIASES[1 + r.nextInt(ALIASES.length - 1)];
        return new AddressForm(alias, recipient, phone, zip, roadAddress, detail, REQUESTS[r.nextInt(REQUESTS.length)], index == 0);
    }
}
