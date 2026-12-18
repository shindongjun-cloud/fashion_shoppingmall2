package com.fashionshop.demo;

import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 데모 리뷰 문장: 실제 쇼핑몰 리뷰처럼 "체형 · 구매 사이즈 → 상품 느낌 → 사이즈 → 한마디"를 섞어 만들어요.
 * 상품 분류(상위 분류 코드)마다 문장이 달라요. 같은 난수 씨앗이면 같은 리뷰가 나와요.
 */
final class DemoReviewTexts {

    private DemoReviewTexts() {
    }

    /** 별점 4~5 (분류별) */
    private static final Map<String, List<String>> GOOD = Map.of(
            "OUTER", List.of(
                    "원단이 두툼한데 생각보다 무겁지 않아서 출퇴근할 때 계속 손이 가요.",
                    "핏이 정말 예뻐요. 어깨선이 자연스럽게 떨어져서 니트 위에 걸쳐도 둔해 보이지 않아요.",
                    "사진보다 실물 색감이 더 고급스러워요. 단추나 마감도 깔끔하고요.",
                    "작년에 산 아우터보다 훨씬 따뜻해요. 안감까지 꼼꼼하게 되어 있어요.",
                    "길이감이 딱 좋아요. 슬랙스에도 데님에도 다 잘 어울려요.",
                    "가격대가 있어서 고민 많이 했는데 받아 보니 잘 샀다 싶어요. 몇 년은 입을 것 같아요.",
                    "주변에서 어디 거냐고 많이 물어봐요. 은근히 포인트가 되는 디자인이에요.",
                    "바람이 잘 안 들어와서 한겨울에도 안에 니트 하나면 충분했어요.",
                    "주머니 위치가 딱 손이 가는 곳에 있어서 편해요.",
                    "카라를 세워도 내려도 다 예뻐요. 실루엣이 깔끔하게 떨어져요.",
                    "출장 갈 때 입었는데 구김이 거의 안 가서 좋았어요.",
                    "색이 너무 무난하지도 튀지도 않아서 매일 입게 돼요."),
            "TOP", List.of(
                    "면이 부드럽고 목 늘어남이 없어서 좋아요. 세탁하고 나서도 형태가 그대로예요.",
                    "단독으로 입어도 예쁘고 아우터 안에 받쳐 입기도 좋아요.",
                    "두께가 적당해서 봄가을에 딱이에요. 비침도 없어요.",
                    "색감이 차분해서 어디에나 잘 맞아요. 다른 색도 사려고요.",
                    "촉감이 좋아서 맨살에 닿아도 전혀 까슬하지 않아요.",
                    "기본템인데 핏이 확실히 달라요. 몸에 붙지 않고 툭 떨어져요.",
                    "넥 라인이 너무 파이지 않아서 단독으로 입기 좋아요.",
                    "도톰한데 통기성이 좋아서 오래 입어도 답답하지 않아요.",
                    "몇 번 빨았는데 색 빠짐이 거의 없어요."),
            "SHIRT", List.of(
                    "원단에 은은한 광택이 있어서 셔츠 하나만 입어도 깔끔해 보여요.",
                    "카라 모양이 예쁘게 잡혀 있어요. 단추 다 잠가도 답답하지 않아요.",
                    "다림질 안 해도 구김이 심하지 않아서 출근용으로 너무 편해요.",
                    "니트 안에 레이어드하기 좋은 두께예요. 소매 길이도 적당해요.",
                    "체크 패턴이 촌스럽지 않고 차분해서 자주 입게 돼요.",
                    "세탁 후에도 줄어든 느낌 없이 그대로예요. 다른 색상도 구매할게요.",
                    "단추 하나하나 마감이 단단해요. 오래 입어도 덜렁거리지 않을 것 같아요.",
                    "팔을 걷어 입어도 예쁘게 접혀요. 여름 빼고 다 입을 수 있겠어요."),
            "KNIT", List.of(
                    "정말 부드러워요. 목에 닿아도 하나도 안 따가워요.",
                    "보풀이 잘 안 생기는 편이에요. 한 달 넘게 자주 입었는데 아직 깨끗해요.",
                    "두께감이 적당해서 코트 안에 입어도 부해 보이지 않아요.",
                    "색이 사진이랑 거의 똑같아요. 톤 다운된 색이라 코디하기 편해요.",
                    "가볍고 따뜻해요. 캐시미어 섞인 게 확실히 느껴져요.",
                    "넥라인이 예쁘게 떨어지고 소매 시보리도 탄탄해요.",
                    "손세탁했는데 늘어나지 않았어요. 관리만 잘하면 오래 입을 것 같아요.",
                    "셔츠 위에 겹쳐 입으면 분위기가 확 살아요.",
                    "니트 특유의 정전기가 거의 없어서 놀랐어요."),
            "BOTTOM", List.of(
                    "허리는 맞고 통은 여유 있어서 편하게 입기 좋아요.",
                    "기장이 딱 복숭아뼈에 떨어져서 수선 안 하고 바로 입었어요.",
                    "주름이 예쁘게 잡혀 있고 원단이 힘이 있어서 핏이 잘 살아요.",
                    "앉았다 일어나도 구김이 별로 없어요. 출근용으로 최고예요.",
                    "와이드한데 과하지 않아요. 다리가 길어 보이는 핏이에요.",
                    "워싱 색감이 너무 예뻐요. 어떤 상의랑도 잘 어울려요.",
                    "허리 뒤쪽 밴딩이 살짝 있어서 밥 먹고 나서도 편해요.",
                    "원단이 두께감 있어서 겨울에도 춥지 않게 입었어요."),
            "SETUP", List.of(
                    "셋업으로 입어도, 따로 입어도 예뻐요. 활용도가 정말 높아요.",
                    "재킷 어깨가 너무 딱딱하지 않아서 편하게 입을 수 있어요.",
                    "원단이 고급스러워서 하객룩으로도 손색없었어요.",
                    "바지 핏이 특히 마음에 들어요. 재킷만 따로 데님에 입어도 좋아요."),
            "ACC", List.of(
                    "부드럽고 따뜻해요. 코트에 둘러 주기만 해도 분위기가 달라져요.",
                    "마감이 깔끔하고 생각보다 튼튼해요.",
                    "색이 차분해서 어떤 옷에도 잘 어울려요. 선물용으로 하나 더 샀어요.",
                    "사이즈가 넉넉해서 여러 방식으로 연출할 수 있어요.",
                    "가죽 질감이 좋아요. 쓸수록 자연스럽게 길들여질 것 같아요.",
                    "가볍고 실용적이에요. 매일 들고 다니고 있어요."),
            "SHOES", List.of(
                    "처음부터 발이 편했어요. 길들이는 기간이 거의 없었어요.",
                    "가죽이 부드럽고 광이 은은하게 나서 고급스러워요.",
                    "쿠션감이 좋아서 하루 종일 걸어도 발이 덜 피곤해요.",
                    "슬랙스에도 데님에도 다 잘 어울리는 디자인이에요.",
                    "굽 높이가 적당해서 키도 살짝 커 보이고 편해요.",
                    "바닥이 미끄럽지 않아서 비 오는 날에도 신기 좋았어요."));

    /** 별점 3 (아쉬운 점이 섞인 문장) */
    private static final List<String> SO_SO = List.of(
            "전체적으로 괜찮은데 사진보다 색이 조금 더 어두워요.",
            "디자인은 마음에 드는데 생각보다 원단이 얇아요.",
            "핏은 예쁜데 가격을 생각하면 조금 아쉬워요.",
            "무난하게 입기 좋아요. 다만 첫 세탁 후 살짝 줄어든 느낌이 있어요.",
            "품질은 괜찮은데 배송이 생각보다 하루 늦게 왔어요.",
            "괜찮긴 한데 제 체형에는 기장이 조금 애매하네요.");

    /** 별점 1~2 */
    private static final List<String> BAD = List.of(
            "사진이랑 색감 차이가 꽤 있어요. 실물은 훨씬 누런 톤이에요.",
            "사이즈가 표기보다 많이 작게 나왔어요. 교환할까 고민 중이에요.",
            "원단이 생각했던 것보다 까슬거려서 맨살에 입기는 어려워요.",
            "봉제선이 조금 삐뚤게 되어 있었어요. 가격 대비 마감이 아쉬워요.");

    private static final Map<String, List<String>> FIT = Map.of(
            "TRUE_TO_SIZE", List.of("평소 사이즈대로 샀는데 딱 맞아요.", "정사이즈예요. 고민하지 말고 평소 입는 사이즈 사세요.",
                    "사이즈는 정사이즈로 생각하시면 돼요.", "핏 고민했는데 평소 사이즈가 제일 예뻐요."),
            "SMALL", List.of("살짝 작게 나온 편이에요. 넉넉하게 입으실 분은 한 사이즈 업 추천해요.",
                    "생각보다 타이트해서 다음엔 한 치수 크게 살 것 같아요.", "어깨가 조금 끼는 느낌이 있어요. 반 사이즈 정도 작아요."),
            "LARGE", List.of("오버핏으로 나와서 생각보다 커요. 정핏 원하시면 한 사이즈 다운하세요.",
                    "여유 있게 나와서 안에 껴입기 좋아요. 정사이즈 원하면 한 치수 작게 추천해요.", "품이 넉넉한 편이에요. 저는 오히려 편해서 좋았어요."));

    private static final List<String> CLOSING = List.of(
            "재구매 의사 있어요!", "배송도 빨랐어요.", "포장도 꼼꼼하게 와서 기분 좋았어요.", "다른 색도 장바구니에 담아 뒀어요.",
            "올해 산 옷 중에 제일 만족스러워요.", "가족 선물로도 하나 더 주문했어요.", "", "", "");

    /** 관리자 답변 (별점별) */
    private static final List<String> REPLY_GOOD = List.of(
            "소중한 후기 감사합니다. 오래도록 즐겨 입으시길 바라요. - SLOW ARCHIVE",
            "마음에 드셨다니 저희도 기뻐요. 다음에도 좋은 옷으로 찾아뵐게요. - SLOW ARCHIVE",
            "정성스러운 리뷰 감사합니다. 세탁은 상세 페이지의 관리 방법을 참고해 주세요. - SLOW ARCHIVE");
    private static final List<String> REPLY_BAD = List.of(
            "불편을 드려 죄송합니다. 교환·반품을 원하시면 마이페이지 주문 내역에서 신청해 주세요. 빠르게 도와드릴게요. - SLOW ARCHIVE",
            "솔직한 후기 감사합니다. 말씀해 주신 부분은 생산팀에 전달해 다음 생산 때 꼭 반영할게요. - SLOW ARCHIVE");

    static int rating(Random r) {
        int x = r.nextInt(100);
        return x < 58 ? 5 : x < 86 ? 4 : x < 96 ? 3 : x < 99 ? 2 : 1;
    }

    static String sizeFeel(Random r) {
        int x = r.nextInt(100);
        return x < 70 ? "TRUE_TO_SIZE" : x < 85 ? "SMALL" : "LARGE";
    }

    /** 리뷰 본문. topCode = 상위 분류 코드(OUTER·TOP …), size = 구매 사이즈 이름, used = 이 상품 리뷰에 이미 쓴 문장(되도록 안 겹치게) */
    static String content(Random r, String topCode, int rating, String sizeFeel, String size, java.util.Set<String> used) {
        StringBuilder b = new StringBuilder();
        boolean clothing = !topCode.equals("ACC") && !topCode.equals("SHOES");
        int[] body = body(r, size, sizeFeel);
        if (clothing && body != null && r.nextInt(100) < 55) {
            b.append(body[0]).append("cm ").append(body[1]).append("kg, ").append(size).append(" 구매했어요. ");
        } else if (topCode.equals("SHOES") && r.nextInt(100) < 60) {
            b.append("평소 ").append(size).append(" 신어요. ");
        }
        List<String> pool = rating >= 4 ? GOOD.getOrDefault(topCode, GOOD.get("TOP")) : rating == 3 ? SO_SO : BAD;
        b.append(fresh(r, pool, used));
        if (rating >= 4 && r.nextInt(100) < 45) b.append(' ').append(fresh(r, pool, used));
        if (!topCode.equals("ACC") || r.nextInt(100) < 30) b.append(' ').append(fresh(r, FIT.get(sizeFeel), used));
        if (rating >= 4) {
            String c = pick(r, CLOSING);
            if (!c.isEmpty()) b.append(' ').append(c);
        }
        return b.toString().strip();
    }

    /**
     * 구매 사이즈에 어울리는 키·몸무게 [cm, kg]. 사이즈를 모르면(FREE·신발) null.
     * "작아요"라고 쓴 사람은 그 사이즈보다 살짝 큰 체형, "커요"는 살짝 작은 체형이에요
     */
    static int[] body(Random r, String size, String sizeFeel) {
        String s = size.toUpperCase();
        int step;   // 0 = S, 1 = M, 2 = L, 3 = XL
        if (s.startsWith("XL")) step = 3;
        else if (s.startsWith("S")) step = 0;
        else if (s.startsWith("M")) step = 1;
        else if (s.startsWith("L")) step = 2;
        else if (s.matches("\\d{2}")) step = Math.max(0, Math.min(3, (Integer.parseInt(s) - 28) / 2));   // 허리 28·30·32·34(36)
        else return null;
        int shift = sizeFeel.equals("SMALL") ? 3 : sizeFeel.equals("LARGE") ? -3 : 0;
        int h = 166 + step * 5 + r.nextInt(7) + shift;
        int w = 56 + step * 7 + r.nextInt(7) + shift * 2;
        return new int[] { h, w };
    }

    /** 이 상품에서 아직 안 쓴 문장 (다 썼으면 아무거나) */
    private static String fresh(Random r, List<String> pool, java.util.Set<String> used) {
        List<String> left = pool.stream().filter(x -> !used.contains(x)).toList();
        String x = pick(r, left.isEmpty() ? pool : left);
        used.add(x);
        return x;
    }

    static String reply(Random r, int rating) {
        return pick(r, rating <= 3 ? REPLY_BAD : REPLY_GOOD);
    }

    private static String pick(Random r, List<String> l) {
        return l.get(r.nextInt(l.size()));
    }
}
