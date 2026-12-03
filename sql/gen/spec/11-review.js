// 리뷰 도메인 2개 (docs/design/reduced/11-review.md, RV 조건)
const { C, G } = require('./h');
const RS = 'REVIEW_STATUS', PR = 'REVIEW_PRIVATE_REASON_TYPE';

const groups = {
  SIZE_FEEL_TYPE: G('사이즈 체감', 'REVIEW', 'SMALL:작아요, TRUE_TO_SIZE:정사이즈, LARGE:커요'),
  REVIEW_STATUS: G('리뷰 상태', 'REVIEW', 'POSTED:게시, HIDDEN:숨김, DELETED:삭제'),
  REVIEW_PRIVATE_REASON_TYPE: G('리뷰 비공개 사유', 'REVIEW', 'ABUSE:욕설, AD:광고, PRIVACY:개인정보 노출, RETURNED:반품 완료, AUTHOR_DELETE:작성자 삭제, WITHDRAW:탈퇴'),
};

const specs = {
  review: {
    auto: 'review_id',
    cols: {
      size_feel_type: C('SIZE_FEEL_TYPE', { nn: true }), status: C(RS, { def: 'POSTED' }), private_reason_type: C(PR, { nn: false }),
      rating: 'TINYINT NOT NULL', review_content: 'VARCHAR(2000) NULL', reply_content: 'VARCHAR(2000) NULL',
    },
    nn: ['order_item_seq', 'member_id', 'sku_id'],
    uk: [{ cols: ['order_id', 'product_id'], note: 'RV-01 한 주문 같은 상품 = 리뷰 1개' }],
    idx: ['product_id, status, created_at', 'member_id'],
    checks: [
      ['rating', 'rating BETWEEN 1 AND 5', 'RV-05'],
      ['content', `status = '${RS}.DELETED' OR CHAR_LENGTH(TRIM(review_content)) >= 10`, 'RV-06'],
      ['reason', `(status = '${RS}.POSTED' AND private_reason_type IS NULL) OR (status = '${RS}.HIDDEN' AND private_reason_type IN ('${PR}.ABUSE','${PR}.AD','${PR}.PRIVACY','${PR}.RETURNED')) OR (status = '${RS}.DELETED' AND private_reason_type IN ('${PR}.AUTHOR_DELETE','${PR}.WITHDRAW'))`, 'RV-07'],
      ['hidden_by', `(private_reason_type IN ('${PR}.ABUSE','${PR}.AD','${PR}.PRIVACY')) = (hidden_by_admin_id IS NOT NULL)`, 'RV-08'],
      ['reply', '(reply_content IS NULL) = (reply_admin_id IS NULL) AND (reply_content IS NULL) = (replied_at IS NULL)', 'RV-09'],
      ['edited', 'review_edited_at IS NULL OR review_edited_at >= created_at', 'RV-10'],
    ],
    fks: [
      ['order_id, order_item_seq, product_id', 'order_item', 'order_id, order_item_seq, product_id', 'order_item'],
      ['member_id', 'member', 'member_id', 'member'],
      ['sku_id, product_id', 'sku', 'sku_id, product_id', 'sku'],
      ['hidden_by_admin_id', 'admin', 'admin_id', 'hidden_by'],
      ['reply_admin_id', 'admin', 'admin_id', 'reply_admin'],
    ],
  },
  review_image: {
    cols: { image_url: 'VARCHAR(1000) NOT NULL' },
    checks: [['seq', 'image_seq BETWEEN 1 AND 5', 'RV-17'], ['url', "image_url LIKE 'https://%' OR image_url LIKE '/%'"]],
    fks: [['review_id', 'review', 'review_id', 'review']],
  },
};
module.exports = { groups, specs };
