package com.fashionshop.demo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** 데모 상품의 이름·가격·설명·실측·고시 값을 만들어요 (같은 Random이면 같은 결과) */
final class DemoNames {

    private DemoNames() {
    }

    /** 카테고리별 [핏·특징, 소재, 상품 종류] */
    private static final Map<String, List<List<String>>> WORDS = Map.ofEntries(
            Map.entry("OUTER-JK", List.of(List.of("오버핏", "레귤러핏", "세미오버", "크롭", "릴렉스드"), List.of("울 블렌드", "코튼 트윌", "나일론", "스웨이드", "코듀로이", "린넨 블렌드"), List.of("싱글 자켓", "블루종", "워크 자켓", "트러커 자켓", "블레이저", "봄버 자켓"))),
            Map.entry("OUTER-CT", List.of(List.of("오버핏", "로브", "레귤러핏", "롱", "하프"), List.of("울 캐시미어", "울 블렌드", "헤링본", "코튼 개버딘", "멜톤"), List.of("싱글 코트", "더블 코트", "발마칸 코트", "트렌치 코트", "체스터 코트"))),
            Map.entry("OUTER-PD", List.of(List.of("오버핏", "숏", "미드", "롱", "후드"), List.of("구스다운", "덕다운", "경량", "리사이클 나일론", "매트"), List.of("푸퍼 패딩", "다운 자켓", "패딩 베스트", "벤치 다운", "후드 패딩"))),
            Map.entry("OUTER-JP", List.of(List.of("오버핏", "레귤러핏", "투웨이", "하프집", "크롭"), List.of("나일론", "립스탑", "코튼", "폴리 트윌", "플리스"), List.of("윈드브레이커", "트랙 자켓", "아노락", "바시티 자켓", "코치 자켓"))),
            Map.entry("TOP-SS", List.of(List.of("오버핏", "레귤러핏", "헤비웨이트", "슬림핏", "박스핏"), List.of("코튼", "슬럽 코튼", "피그먼트", "에어 메쉬", "실켓"), List.of("반팔 티셔츠", "포켓 티셔츠", "그래픽 티셔츠", "로고 티셔츠", "베이직 티셔츠"))),
            Map.entry("TOP-LS", List.of(List.of("오버핏", "레귤러핏", "슬림핏", "릴렉스드", "레이어드"), List.of("코튼", "와플", "스트라이프", "저지", "모달 코튼"), List.of("긴팔 티셔츠", "헨리넥 티셔츠", "롱슬리브", "럭비 셔츠", "베이직 롱슬리브"))),
            Map.entry("TOP-SW", List.of(List.of("오버핏", "레귤러핏", "빈티지", "헤비", "크롭"), List.of("기모", "루프백", "코튼 테리", "피그먼트", "투톤"), List.of("맨투맨", "스웨트셔츠", "크루넥", "로고 맨투맨", "하프집 스웨트"))),
            Map.entry("TOP-HD", List.of(List.of("오버핏", "레귤러핏", "빈티지", "헤비", "투웨이"), List.of("기모", "루프백", "코튼 테리", "피그먼트", "플리스"), List.of("후드티", "후드 집업", "로고 후드", "스트링 후드", "아노락 후드"))),
            Map.entry("KNIT-KN", List.of(List.of("오버핏", "레귤러핏", "루즈핏", "크롭", "드롭숄더"), List.of("램스울", "캐시미어 블렌드", "모헤어", "케이블", "와플"), List.of("라운드 니트", "브이넥 니트", "케이블 니트", "하프집 니트", "꽈배기 니트"))),
            Map.entry("KNIT-CD", List.of(List.of("오버핏", "레귤러핏", "숏", "루즈핏", "크롭"), List.of("램스울", "캐시미어 블렌드", "모헤어", "코튼", "케이블"), List.of("브이넥 가디건", "라운드 가디건", "숄칼라 가디건", "집업 가디건", "카라 가디건"))),
            Map.entry("KNIT-TN", List.of(List.of("슬림핏", "레귤러핏", "루즈핏", "세미오버", "베이직"), List.of("메리노울", "캐시미어 블렌드", "울 블렌드", "골지", "모크넥"), List.of("목폴라", "터틀넥 니트", "하프 터틀넥", "모크넥 니트", "폴라 니트"))),
            Map.entry("BOTTOM-SL", List.of(List.of("와이드", "테이퍼드", "스트레이트", "세미와이드", "원턱"), List.of("울 블렌드", "폴리 트윌", "TR", "린넨 블렌드", "코튼"), List.of("슬랙스", "투턱 슬랙스", "밴딩 슬랙스", "크롭 슬랙스", "핀턱 슬랙스"))),
            Map.entry("BOTTOM-DN", List.of(List.of("와이드", "스트레이트", "테이퍼드", "슬림", "부츠컷"), List.of("셀비지", "논워시", "미드워시", "라이트워시", "블랙"), List.of("데님 팬츠", "청바지", "카펜터 데님", "원턱 데님", "빈티지 데님"))),
            Map.entry("BOTTOM-CN", List.of(List.of("와이드", "스트레이트", "테이퍼드", "세미와이드", "릴렉스드"), List.of("코튼 트윌", "치노", "코듀로이", "피그먼트", "스트레치"), List.of("치노 팬츠", "면바지", "카고 팬츠", "퍼티그 팬츠", "밴딩 팬츠"))),
            Map.entry("BOTTOM-TR", List.of(List.of("와이드", "조거", "스트레이트", "테이퍼드", "세미와이드"), List.of("기모", "코튼 테리", "나일론", "져지", "플리스"), List.of("트레이닝 팬츠", "스웨트 팬츠", "조거 팬츠", "트랙 팬츠", "밴딩 팬츠"))),
            Map.entry("BOTTOM-SH", List.of(List.of("와이드", "버뮤다", "릴렉스드", "숏", "레귤러"), List.of("코튼", "린넨 블렌드", "나일론", "데님", "시어서커"), List.of("반바지", "버뮤다 팬츠", "카고 쇼츠", "스웨트 쇼츠", "치노 쇼츠"))),
            Map.entry("SETUP-ST", List.of(List.of("싱글", "더블", "릴렉스드", "세미오버", "슬림"), List.of("울", "울 블렌드", "린넨 블렌드", "TR", "코튼"), List.of("수트 셋업", "투피스 수트", "캐주얼 수트", "블레이저 셋업", "체크 수트"))),
            Map.entry("SETUP-TR", List.of(List.of("오버핏", "레귤러핏", "레트로", "와이드", "베이직"), List.of("나일론", "코튼 테리", "기모", "트리코트", "벨벳"), List.of("트레이닝 셋업", "트랙 수트", "스웨트 셋업", "져지 셋업", "윈드 셋업"))),
            Map.entry("SETUP-DN", List.of(List.of("오버핏", "레귤러핏", "와이드", "빈티지", "워크"), List.of("셀비지", "미드워시", "라이트워시", "논워시", "블랙"), List.of("데님 셋업", "데님 자켓 셋업", "청청 셋업", "트러커 셋업", "카펜터 셋업"))),
            Map.entry("ACC-GL", List.of(List.of("라운드", "스퀘어", "보스턴", "하금테", "오벌"), List.of("메탈", "아세테이트", "티타늄", "뿔테", "투톤"), List.of("안경테", "안경", "뿔테 안경", "블루라이트 안경", "데일리 안경"))),
            Map.entry("ACC-MF", List.of(List.of("베이직", "롱", "와이드", "체크", "프린지"), List.of("램스울", "캐시미어 블렌드", "울", "니트", "아크릴"), List.of("머플러", "목도리", "스카프", "니트 머플러", "체크 머플러"))),
            Map.entry("ACC-NK", List.of(List.of("볼드", "미니멀", "레이어드", "슬림", "빈티지"), List.of("실버 925", "스테인리스", "써지컬", "골드 도금", "비즈"), List.of("체인 목걸이", "펜던트 목걸이", "볼 체인", "쿠반 체인", "스네이크 체인"))),
            Map.entry("ACC-BR", List.of(List.of("볼드", "미니멀", "레이어드", "슬림", "빈티지"), List.of("실버 925", "스테인리스", "가죽", "비즈", "우드"), List.of("체인 팔찌", "뱅글", "비즈 팔찌", "가죽 팔찌", "링크 팔찌"))),
            Map.entry("ACC-CP", List.of(List.of("언스트럭처", "볼", "베이직", "로고", "워시드"), List.of("코튼", "울", "나일론", "코듀로이", "니트"), List.of("볼캡", "비니", "버킷햇", "캠프캡", "트러커 캡"))),
            Map.entry("ACC-BG", List.of(List.of("미니", "데일리", "빅", "투웨이", "멀티포켓"), List.of("나일론", "캔버스", "레더", "코듀라", "리사이클"), List.of("백팩", "토트백", "메신저백", "크로스백", "숄더백"))),
            Map.entry("ACC-BT", List.of(List.of("베이직", "클래식", "와이드", "슬림", "빈티지"), List.of("소가죽", "스웨이드", "캔버스", "웨빙", "브레이드"), List.of("벨트", "가죽 벨트", "캐주얼 벨트", "웨빙 벨트", "드레스 벨트"))),
            Map.entry("ACC-SK", List.of(List.of("베이직", "스포츠", "로고", "골지", "스트라이프"), List.of("코튼", "쿠션", "울 블렌드", "메쉬", "링클"), List.of("크루 삭스", "장목 양말", "중목 양말", "스니커즈 삭스", "양말 3팩"))),
            Map.entry("SHOES-SL", List.of(List.of("컴포트", "베이직", "로고", "투스트랩", "플랫폼"), List.of("EVA", "러버", "레더", "스웨이드", "쿠션"), List.of("슬라이드", "슬리퍼", "샌들", "쪼리", "뮬"))),
            Map.entry("SHOES-SN", List.of(List.of("로우", "하이", "레트로", "러닝", "청키"), List.of("레더", "캔버스", "스웨이드", "메쉬", "니트"), List.of("스니커즈", "운동화", "러닝화", "코트 스니커즈", "트레이너"))),
            Map.entry("SHOES-DR", List.of(List.of("클래식", "플레인토", "윙팁", "캡토", "청키"), List.of("소가죽", "스웨이드", "카프 레더", "폴리시드 레더", "누벅"), List.of("더비 슈즈", "옥스포드", "로퍼", "첼시 부츠", "몽크 스트랩"))));

    static String uniqueName(String leafCode, Random r, Set<String> used) {
        List<List<String>> w = WORDS.get(leafCode);
        if (w == null) throw new IllegalStateException("이름 단어가 없는 카테고리: " + leafCode);
        for (int tries = 0; tries < 200; tries++) {
            String name = pick(w.get(0), r) + " " + pick(w.get(1), r) + " " + pick(w.get(2), r);
            if (used.add(name)) return name;
        }
        throw new IllegalStateException("이름을 더 만들 수 없어요: " + leafCode);
    }

    private static String pick(List<String> list, Random r) {
        return list.get(r.nextInt(list.size()));
    }

    /** 범위 안에서 1,000원 단위, 절반은 끝자리 900원 (예: 129,000 / 128,900) */
    static long price(long min, long max, Random r) {
        long thousand = (min + (long) (r.nextDouble() * (max - min))) / 1000 * 1000;
        if (thousand < 1000) thousand = 1000;
        return r.nextBoolean() ? thousand : thousand - 100;
    }

    static String description(String leafCode, String name, String colorName, Random r) {
        String fit = switch (leafCode.substring(0, leafCode.indexOf('-'))) {
            case "OUTER" -> "레이어드하기 좋은 여유 있는 품으로, 데일리 아우터로 활용하기 좋아요.";
            case "TOP", "KNIT", "SHIRT" -> "단독으로도, 아우터 안에 받쳐 입기에도 부담 없는 기본 실루엣이에요.";
            case "BOTTOM" -> "허리부터 밑단까지 자연스럽게 떨어지는 라인으로 어떤 상의와도 잘 어울려요.";
            case "SETUP" -> "상·하의를 함께 입어도, 따로 나눠 입어도 좋은 셋업 구성이에요.";
            case "SHOES" -> "발볼과 쿠션을 고려한 편안한 착화감으로 하루 종일 신기 좋아요.";
            default -> "캐주얼 룩에 포인트가 되는 데일리 아이템이에요.";
        };
        String[] care = {"세탁 전 케어라벨을 꼭 확인해 주세요.", "첫 세탁은 단독 손세탁을 권장해요.", "직사광선을 피해 그늘에서 말려 주세요."};
        // colorName: 컬러가 여럿이면 "블랙, 네이비, 그레이"
        return colorName + " 컬러로 나온 " + name + "입니다. " + fit + " " + care[r.nextInt(care.length)]
                + "\n※ 모니터 환경에 따라 실제 색상과 다를 수 있어요. (데모 상품: 실제로 판매하지 않아요)";
    }

    /** 실측 (항목 코드 → 사이즈 순서대로 값). 신발·잡화는 실측 항목 코드가 없어 "총장"으로 적어요 (확인 필요) */
    static Map<String, BigDecimal[]> measurements(String leafCode, String sizeGroup, int sizeCount, Random r) {
        Map<String, BigDecimal[]> m = new LinkedHashMap<>();
        double j = r.nextInt(5) - 2;   // 상품마다 조금씩 다르게 (-2~+2cm)
        switch (sizeGroup) {
            case "TOP" -> {
                boolean outer = leafCode.startsWith("OUTER") || leafCode.startsWith("SETUP");
                boolean shortSleeve = leafCode.equals("TOP-SS");
                m.put("MEASUREMENT_ITEM.SHOULDER", series(44 + j + (outer ? 2 : 0), 2, sizeCount));
                m.put("MEASUREMENT_ITEM.CHEST", series(53 + j + (outer ? 3 : 0), 2.5, sizeCount));
                m.put("MEASUREMENT_ITEM.SLEEVE", series(shortSleeve ? 20 + j / 2 : 60 + j, shortSleeve ? 1 : 1.5, sizeCount));
                m.put("MEASUREMENT_ITEM.LENGTH", series((leafCode.equals("OUTER-CT") ? 100 : outer ? 72 : 69) + j, 2, sizeCount));
            }
            case "BOTTOM" -> {
                boolean shorts = leafCode.equals("BOTTOM-SH");
                m.put("MEASUREMENT_ITEM.WAIST", series(37 + j / 2, 2.5, sizeCount));
                m.put("MEASUREMENT_ITEM.HIP", series(50 + j, 2.5, sizeCount));
                m.put("MEASUREMENT_ITEM.THIGH", series(31 + j, 1.5, sizeCount));
                m.put("MEASUREMENT_ITEM.RISE", series(29 + j / 2, 0.8, sizeCount));
                m.put("MEASUREMENT_ITEM.LENGTH", series(shorts ? 46 + j : 101 + j, 1, sizeCount));
                m.put("MEASUREMENT_ITEM.HEM", series(shorts ? 30 + j : 20 + j / 2, shorts ? 1 : 0.8, sizeCount));
            }
            case "SHOES" -> m.put("MEASUREMENT_ITEM.LENGTH", series(25.0, 0.5, sizeCount));   // 발길이(cm)
            default -> {
                double v = switch (leafCode) {
                    case "ACC-GL" -> 14.0;   // 안경 가로
                    case "ACC-MF" -> 180;    // 머플러 길이
                    case "ACC-NK" -> 50;     // 목걸이 길이
                    case "ACC-BR" -> 19;     // 팔찌 둘레
                    case "ACC-CP" -> 58;     // 모자 둘레
                    case "ACC-BG" -> 42;     // 가방 높이
                    case "ACC-BT" -> 115;    // 벨트 길이
                    default -> 24;           // 양말 길이
                };
                m.put("MEASUREMENT_ITEM.LENGTH", series(v + (v > 30 ? j : 0), 0, sizeCount));
            }
        }
        return m;
    }

    private static BigDecimal[] series(double start, double step, int n) {
        BigDecimal[] a = new BigDecimal[n];
        for (int i = 0; i < n; i++) a[i] = BigDecimal.valueOf(Math.max(1, start + step * i));
        return a;
    }

    /** 상품정보제공고시 값 (법령 항목 번호 → 내용, V17 항목 번호와 같아요) */
    static Map<Integer, String> notices(String noticeCategory, String leafCode, String colorName, LocalDateTime saleStart, Random r) {
        String[] countries = {"대한민국", "중국", "베트남"};
        String country = countries[r.nextInt(countries.length)];
        String maker = "(주)데모패션 (데모 회사)";
        String made = saleStart.minusMonths(1 + r.nextInt(3)).toLocalDate().toString().substring(0, 7);
        String warranty = "관련 법 및 소비자분쟁해결기준에 따라 보상해요";
        String as = "데모패션 고객센터 1588-0000 (데모 번호)";
        Map<Integer, String> n = new LinkedHashMap<>();
        switch (noticeCategory) {
            case "CLOTHING" -> {
                n.put(1, material(leafCode));
                n.put(2, colorName);
                n.put(3, leafCode.startsWith("BOTTOM") ? "28, 30, 32, 34, 36 (상세 실측표 참고)"
                        : leafCode.equals("ACC-SK") ? "FREE (250~280mm)" : "S, M, L, XL (상세 실측표 참고)");
                n.put(4, maker);
                n.put(5, country);
                n.put(6, "케어라벨의 세탁 방법을 따라 주세요. 건조기 사용 시 줄어들 수 있어요");
                n.put(7, made);
                n.put(8, warranty);
                n.put(9, as);
            }
            case "SHOES" -> {
                n.put(1, leafCode.equals("SHOES-SN") ? "겉감: 합성피혁·메쉬 / 안감: 폴리에스터 / 밑창: 고무" : leafCode.equals("SHOES-DR") ? "겉감: 소가죽 / 안감: 돈피 / 밑창: 고무" : "EVA·고무");
                n.put(2, colorName);
                n.put(3, "250~280mm / 굽 높이 " + (2 + r.nextInt(3)) + "cm");
                n.put(4, maker);
                n.put(5, country);
                n.put(6, "물에 젖으면 그늘에서 말려 주세요. 가죽은 전용 크림으로 관리해 주세요");
                n.put(7, warranty);
                n.put(8, as);
            }
            case "BAG" -> {
                n.put(1, "백팩·토트·크로스백");
                n.put(2, "겉감: 나일론 또는 캔버스 / 안감: 폴리에스터");
                n.put(3, colorName);
                n.put(4, "가로 30cm × 세로 42cm × 폭 14cm 내외");
                n.put(5, maker);
                n.put(6, country);
                n.put(7, "무거운 물건을 넣으면 형태가 변할 수 있어요");
                n.put(8, warranty);
                n.put(9, as);
            }
            default -> {   // ACCESSORY
                n.put(1, switch (leafCode) {
                    case "ACC-GL" -> "안경테"; case "ACC-MF" -> "머플러"; case "ACC-NK" -> "목걸이";
                    case "ACC-BR" -> "팔찌"; case "ACC-CP" -> "모자"; case "ACC-BT" -> "벨트"; default -> "패션잡화";
                });
                n.put(2, material(leafCode));
                n.put(3, "FREE (상세 실측표 참고)");
                n.put(4, maker);
                n.put(5, country);
                n.put(6, "물·땀에 닿으면 마른 천으로 닦아 주세요");
                n.put(7, warranty);
                n.put(8, as);
            }
        }
        return n;
    }

    private static String material(String leafCode) {
        return switch (leafCode) {
            case "OUTER-CT" -> "겉감: 울 70%, 폴리에스터 30% / 안감: 폴리에스터 100%";
            case "OUTER-PD" -> "겉감: 나일론 100% / 충전재: 오리털(솜털 80%, 깃털 20%)";
            case "OUTER-JK", "OUTER-JP" -> "겉감: 폴리에스터 65%, 면 35% / 안감: 폴리에스터 100%";
            case "KNIT-KN", "KNIT-CD", "KNIT-TN", "KNIT-PL", "TOP-SW" -> "울 70%, 캐시미어 20%, 나일론 10%";
            case "BOTTOM-DN", "SETUP-DN" -> "면 98%, 폴리우레탄 2%";
            case "BOTTOM-SL", "SETUP-ST" -> "폴리에스터 70%, 레이온 26%, 폴리우레탄 4%";
            case "BOTTOM-TR", "SETUP-TR" -> "면 80%, 폴리에스터 20%";
            case "ACC-SK" -> "면 80%, 폴리에스터 17%, 폴리우레탄 3%";
            case "ACC-GL" -> "테: 아세테이트·메탈 혼합";
            case "ACC-MF" -> "울 70%, 나일론 30%";
            case "ACC-NK", "ACC-BR" -> "실버 925 또는 스테인리스 스틸";
            case "ACC-CP" -> "면 100%";
            case "ACC-BT" -> "소가죽 100% / 버클: 황동";
            default -> "면 100%";
        };
    }
}
