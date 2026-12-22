package com.getit.account;

import com.getit.account.ReviewableOrderReader.ReviewableOrder;
import com.getit.account.dto.ReviewResponse;
import com.getit.account.dto.SellerReviewItem;
import com.getit.account.dto.SellerReviewsResponse;
import com.getit.account.dto.WriteReviewRequest;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.security.CurrentUserProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리뷰 작성과 공개 조회. 계약의 정본은 docs/api/account-api.md §5이고 규범 문장은
 * {@code ACC-REV-001~006}·{@code ACC-VIBE-001}이다.
 *
 * <h2>두 점수의 계산 방식이 다르다</h2>
 * <ul>
 *   <li>{@code review_score}는 <b>전체 평균 재계산</b>이다({@code ACC-REV-005}). 증분이 아니다 —
 *       증분으로 누적하면 반올림 오차가 쌓이고 리뷰가 지워질 일이 없어도 되돌릴 수 없다.
 *       리뷰가 0건이면 NULL이며 0.00으로 바꾸지 않는다({@code ACC-REV-006}).</li>
 *   <li>{@code encore_vibe_score}는 <b>baseline 50에서 시작하는 델타 누적</b>이고 0~100으로
 *       클램프한다({@code ACC-VIBE-001}). 평균이 아니므로 "평가 없음"을 표현할 필요가 없다.</li>
 * </ul>
 *
 * <p>둘 다 리뷰 저장과 <b>같은 트랜잭션</b>에서 갱신한다. 롤백되면 함께 되돌아간다.
 */
@Service
public class ReviewService {

    /** 점수별 고정 가감치({@code ACC-VIBE-001}). 평균이 아니라 이 표가 정본이다. */
    private static final Map<Integer, Integer> VIBE_DELTA =
            Map.of(1, -5, 2, -3, 3, 0, 4, 3, 5, 5);

    private static final int VIBE_MIN = 0;
    private static final int VIBE_MAX = 100;

    private final ReviewRepository reviewRepository;
    private final UserRepository userRepository;
    private final ReviewableOrderReader orderReader;
    private final CurrentUserProvider currentUserProvider;
    private final CursorCodec cursorCodec;

    public ReviewService(
            ReviewRepository reviewRepository,
            UserRepository userRepository,
            ReviewableOrderReader orderReader,
            CurrentUserProvider currentUserProvider,
            CursorCodec cursorCodec) {
        this.reviewRepository = reviewRepository;
        this.userRepository = userRepository;
        this.orderReader = orderReader;
        this.currentUserProvider = currentUserProvider;
        this.cursorCodec = cursorCodec;
    }

    /**
     * 리뷰 1건 작성. 주문당 하나이며 그 주문의 구매자만 쓸 수 있다({@code ACC-REV-001}).
     *
     * <p>수정·삭제 경로는 존재하지 않는다({@code ACC-REV-004}).
     *
     * <p><b>{@code READ_COMMITTED}인 이유가 있다.</b> 기본 격리 수준은 첫 조회 시점의 스냅숏을 끝까지 쓴다. 판매자
     * 행의 잠금을 기다리는 동안 앞 리뷰가 커밋돼도 평균을 낼 때 보이지 않아, 나중 리뷰가 자기 점수만으로 낸 평균이
     * 남는다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReviewResponse write(Long orderId, WriteReviewRequest request) {
        Long reviewerId = currentUserProvider.requireUserId();
        ReviewableOrder order = orderReader.find(orderId)
                .orElseThrow(ReviewErrors::orderNotFound);
        // 판매자와 제3자는 403이다 — 존재를 은닉하는 404로 바꾸지 않는다.
        //
        // §5의 액터는 "USER(그 주문의 구매자)"뿐이다. 관리자도 남의 주문에는 쓸 수 없다.
        if (!order.buyerId().equals(reviewerId)) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        if (!order.isConfirmed()) {
            throw ReviewErrors.orderNotReviewable();
        }
        if (reviewRepository.existsByOrderId(orderId)) {
            throw ReviewErrors.reviewAlreadyExists();
        }

        // 판매자 행을 먼저 잠근다. review INSERT의 FK 공유 잠금과 집계 UPDATE의 배타 잠금이
        // 엇갈려 데드락이 나는 것을 막는다(UserRepository.findByIdForUpdate 참고).
        userRepository.findByIdForUpdate(order.sellerId())
                .orElseThrow(ProfileErrors::userNotFound);

        Review review = Review.write(
                orderId, reviewerId, order.sellerId(), request.score(), request.comment());
        try {
            // 위 검사와 INSERT 사이의 경쟁은 ux_review_order가 막는다. 위반은 409다.
            reviewRepository.saveAndFlush(review);
        } catch (DataIntegrityViolationException e) {
            throw ReviewErrors.reviewAlreadyExists();
        }

        BigDecimal average = recalculateAverage(order.sellerId());
        userRepository.applyReviewAggregates(
                order.sellerId(),
                average,
                VIBE_DELTA.getOrDefault(request.score(), 0),
                VIBE_MIN,
                VIBE_MAX);
        // 증분과 클램프는 위 UPDATE 문이 했다. 응답에 실을 값은 갱신 이후를 다시 읽는다 —
        // 여기서 애플리케이션이 현재 값을 읽어 더하면 같은 판매자에게 동시에 달린 리뷰의
        // 델타 하나가 조용히 사라진다.
        int vibe = userRepository.findById(order.sellerId())
                .orElseThrow(ProfileErrors::userNotFound)
                .getEncoreVibeScore();

        String reviewerNickname = userRepository.findById(reviewerId)
                .orElseThrow(() -> ApiException.of(ErrorCode.UNAUTHENTICATED))
                .getNickname();
        return ReviewResponse.of(review, reviewerNickname, average, vibe);
    }

    /**
     * 공개 조회. <b>인증이 필요하지 않고 소유 조건도 없다</b>({@code ACC-PROF-004}).
     * 없는 회원만 404다.
     */
    @Transactional(readOnly = true)
    public SellerReviewsResponse listForSeller(Long sellerId, CursorPageRequest page) {
        User seller = userRepository.findById(sellerId)
                .orElseThrow(ProfileErrors::userNotFound);
        Cursor cursor = page.cursor();

        List<ReviewRow> found = reviewRepository.findPage(
                sellerId,
                cursor == null ? null : cursor.createdAt(),
                cursor == null ? null : cursor.id(),
                Limit.of(page.fetchSize()));

        // 한 건 더 읽어 다음 페이지 존재 여부를 판단한다. 그 한 건은 응답에 싣지 않는다.
        boolean hasNext = found.size() > page.limit();
        List<ReviewRow> rows = hasNext ? found.subList(0, page.limit()) : found;
        List<SellerReviewItem> items = rows.stream().map(SellerReviewItem::of).toList();

        String nextCursor = null;
        if (hasNext) {
            ReviewRow last = rows.get(rows.size() - 1);
            nextCursor = cursorCodec.encode(new Cursor(last.createdAt(), last.id()));
        }
        return new SellerReviewsResponse(
                items,
                nextCursor,
                hasNext,
                seller.getReviewScore(),
                reviewRepository.countBySellerId(sellerId));
    }

    /**
     * 전체 평균 재계산. {@code DECIMAL(3,2)}에 맞춰 소수점 둘째 자리로 반올림한다.
     *
     * @return 리뷰가 없으면 {@code null}({@code ACC-REV-006})
     */
    private BigDecimal recalculateAverage(Long sellerId) {
        Double average = reviewRepository.averageScoreOf(sellerId);
        return average == null
                ? null
                : BigDecimal.valueOf(average).setScale(2, RoundingMode.HALF_UP);
    }

}
