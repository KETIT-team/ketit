package com.getit.listing;

import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 매물 등록·수정의 공통 도메인 검증. 정본은 docs/api/listing-api.md §2와 §3의 검증 순서다.
 *
 * <p>등록과 수정에 <b>같은 규칙</b>을 적용한다. 수정은 "실린 필드만 바꾸고 나머지는 그대로"이므로
 * 호출자가 병합을 끝낸 {@link Candidate}를 넘기고, 여기서는 그 최종 상태를 본다.
 *
 * <p>Bean Validation 애너테이션을 쓰지 않는 이유는 §3이 위반마다 고유 오류코드를 규정하기
 * 때문이다({@code SEAT_FIELDS_NOT_ALLOWED}, {@code PRICE_EXCEEDS_FACE_VALUE} 등).
 *
 * <h2>왜 대부분 즉시 던지는가</h2>
 * §3의 "검증 순서"가 단계에 번호를 매겨 규정한다. 뒤 단계는 앞 단계가 통과했음을 전제하므로
 * (예: 가격 상한 검사는 {@code face_value}가 확정된 뒤에만 의미가 있다) 첫 위반에서 끊고
 * 그 코드를 그대로 낸다. 여러 개를 모아 던지는 곳은 <b>공통 필수 필드</b> 하나뿐이다 —
 * 거기서는 어느 것도 다른 것의 전제가 아니라서 한 번에 다 보여주는 편이 낫다.
 *
 * <h2>{@code present}가 따로 필요한 이유</h2>
 * "금지 필드"는 최종 상태가 아니라 <b>요청에 실렸는가</b>로 판정한다. 좌석유형을
 * {@code STANDING}으로 바꾸는 수정에서 옛 {@code floor}는 자동으로 비워지지만(§3 PATCH 부수
 * 효과 7), 같은 요청이 {@code floor}를 명시적으로 실어 보내면 422다. 최종 값만 보면 두 경우가
 * 구분되지 않는다.
 */
@Component
public class ListingValidator {

    /** 가격 눈금과 하한. 둘 다 1,000원이다({@code LIST-PRICE-006}). */
    private static final int PRICE_STEP = 1_000;
    /** LIST-REG-008. 화면(ListingEditor)이 같은 값을 쓴다 — 둘 중 하나만 바꾸면 갈라진다. */
    static final int MAX_QUANTITY = 20;
    static final int MIN_FLOOR = -10;
    static final int MAX_FLOOR = 99;
    static final int MAX_FACE_VALUE = 100_000_000;

    private static final Set<String> LISTING_TYPES = Set.of(Listing.TYPE_NORMAL, Listing.TYPE_DUTCH);
    private static final Set<String> SEAT_TYPES =
            Set.of(Listing.SEAT_TYPE_RESERVED, Listing.SEAT_TYPE_STANDING);
    private static final Set<String> DELIVERY_METHODS = Set.of("PIN", "ONSITE", "SHIPPING", "OTHER");

    private static final int MAX_DESCRIPTION_LENGTH = 1_000;

    /** 지정석 전용 필드. 스탠딩 요청에 실리면 422다. */
    static final Set<String> RESERVED_ONLY_FIELDS = Set.of("floor", "rowNo", "seatNumbers");
    /** 스탠딩 전용 필드. 지정석 요청에 실리면 422다. */
    static final Set<String> STANDING_ONLY_FIELDS = Set.of("entryNo");

    /**
     * 병합이 끝난 최종 상태를 검증한다. 위반이 있으면 그 자리에서 던진다.
     *
     * @param candidate 최종 상태
     */
    public void validate(Candidate candidate) {
        validateRequired(candidate);
        validateSeatFields(candidate);
        validateAdjacency(candidate);
        validateDelivery(candidate);
        validateFaceValue(candidate);
        validatePricing(candidate);
        validateDescription(candidate);
    }

    // ---- 2단계: 공통 필수 필드 --------------------------------------------

    private void validateRequired(Candidate c) {
        List<FieldErrorItem> errors = new ArrayList<>();

        if (c.quantity() == null || c.quantity() < 1) {
            errors.add(new FieldErrorItem("quantity", "REQUIRED", "매수는 1 이상이어야 합니다."));
        } else if (c.quantity() > MAX_QUANTITY) {
            errors.add(new FieldErrorItem("quantity", "RANGE", "매수는 " + MAX_QUANTITY + " 이하여야 합니다."));
        }
        if (isBlank(c.seatGrade())) {
            errors.add(new FieldErrorItem("seatGrade", "REQUIRED", "좌석등급을 입력해 주세요."));
        }
        if (c.seatType() == null || !SEAT_TYPES.contains(c.seatType())) {
            errors.add(new FieldErrorItem("seatType", "REQUIRED", "좌석유형을 선택해 주세요."));
        }
        if (c.type() == null || !LISTING_TYPES.contains(c.type())) {
            errors.add(new FieldErrorItem("type", "REQUIRED", "매물유형을 선택해 주세요."));
        }
        if (c.delivery() == null) {
            errors.add(new FieldErrorItem("delivery", "REQUIRED", "거래방식을 선택해 주세요."));
        }

        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    // ---- 4단계: 좌석유형 분기 --------------------------------------------

    private void validateSeatFields(Candidate c) {
        boolean reserved = Listing.SEAT_TYPE_RESERVED.equals(c.seatType());
        Set<String> forbidden = reserved ? STANDING_ONLY_FIELDS : RESERVED_ONLY_FIELDS;

        for (String field : forbidden) {
            if (c.present().contains(field)) {
                throw seatFieldsNotAllowed(field);
            }
        }

        if (reserved) {
            validateReservedSeat(c);
        } else {
            validateStandingSeat(c);
        }
    }

    private void validateReservedSeat(Candidate c) {
        if (c.floor() == null || isBlank(c.rowNo()) || c.seatNumbers() == null) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "seatNumbers", "REQUIRED", "지정석은 층·열·좌석번호가 모두 필요합니다.")));
        }
        if (c.floor() < MIN_FLOOR || c.floor() > MAX_FLOOR) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "floor", "RANGE", "층은 " + MIN_FLOOR + "~" + MAX_FLOOR + " 사이여야 합니다.")));
        }
        if (c.seatNumbers().size() != c.quantity()) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "SEAT_NUMBERS_COUNT_MISMATCH",
                    "좌석번호 개수가 매수와 다릅니다.");
        }
        if (new HashSet<>(c.seatNumbers()).size() != c.seatNumbers().size()) {
            // 실제로 검사하는 연석 조건은 이 중복 금지 하나다. 좌석번호의 산술적 연속성은
            // 요구하지 않는다 — 홀짝 번호 체계에서 나란한 좌석이 5·7일 수 있다(§3 POST).
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "SEAT_NUMBER_DUPLICATED",
                    "좌석번호가 중복됐습니다.");
        }
        requireNumbers(c.seatNumbers(), "seatNumbers");
    }

    private void validateStandingSeat(Candidate c) {
        if (c.entryNo() == null) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "entryNo", "REQUIRED", "스탠딩은 입장번호가 필요합니다.")));
        }
        if (c.entryNo().size() != c.quantity()) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "ENTRY_NUMBERS_COUNT_MISMATCH",
                    "입장번호 개수가 매수와 다릅니다.");
        }
        requireNumbers(c.entryNo(), "entryNo");
    }

    // ---- 5단계: 연석 보증 ------------------------------------------------

    private void validateAdjacency(Candidate c) {
        if (!c.sellerAttestedAdjacent()) {
            return;
        }
        boolean allowed = Listing.SEAT_TYPE_RESERVED.equals(c.seatType()) && c.quantity() >= 2;
        if (!allowed) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "ADJACENCY_NOT_ALLOWED",
                    "연석 보증은 지정석 2매 이상에서만 쓸 수 있습니다.");
        }
    }

    // ---- 6단계: 거래방식 --------------------------------------------------

    private void validateDelivery(Candidate c) {
        if (c.delivery().isEmpty()) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "DELIVERY_METHOD_REQUIRED",
                    "거래방식을 하나 이상 선택해 주세요.");
        }
        if (c.delivery().stream().anyMatch(value -> value == null || !DELIVERY_METHODS.contains(value))) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "delivery", "DELIVERY_METHOD_INVALID", "거래방식이 올바르지 않습니다.")));
        }
    }

    // ---- 7단계: 정가 ------------------------------------------------------

    private void validateFaceValue(Candidate c) {
        if (c.faceValue() == null) {
            // 파싱 실패 공연에서만 도달한다. 파싱 성공이면 서버가 이미 채웠다(§2.1).
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "FACE_VALUE_REQUIRED",
                    "정가를 입력해 주세요.");
        }
        if (c.faceValue() < 1 || c.faceValue() > MAX_FACE_VALUE) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "faceValue", "FACE_VALUE_INVALID", "정가는 1원 이상 1억 원 이하여야 합니다.")));
        }
    }

    // ---- 8단계: 가격 눈금·상한·더치 파라미터 --------------------------------

    private void validatePricing(Candidate c) {
        if (Listing.TYPE_DUTCH.equals(c.type())) {
            validateDutchPricing(c);
        } else {
            validateNormalPricing(c);
        }
    }

    private void validateNormalPricing(Candidate c) {
        if (c.present().contains("dutch")) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "dutch", "FIELD_NOT_EDITABLE", "일반매물에는 더치 조건을 실을 수 없습니다.")));
        }
        Integer price = c.price();
        if (price == null) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "price", "REQUIRED", "판매가를 입력해 주세요.")));
        }
        requirePriceUnit(price);
        if (price > c.faceValue()) {
            throw priceExceedsFaceValue();
        }
    }

    private void validateDutchPricing(Candidate c) {
        if (c.present().contains("price")) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "price", "FIELD_NOT_EDITABLE", "더치옥션은 판매가를 직접 정하지 않습니다.")));
        }
        if (c.present().contains("negotiable")) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "negotiable", "FIELD_NOT_EDITABLE", "더치옥션은 가격제안 대상이 아닙니다.")));
        }
        DutchCandidate dutch = c.dutch();
        if (dutch == null || dutch.startPrice() == null || dutch.floorPrice() == null
                || dutch.stepAmount() == null || (dutch.stepIntervalMin() == null && dutch.stepIntervalSec() == null)
                || dutch.startedAt() == null) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "dutch", "REQUIRED", "더치옥션 조건을 모두 입력해 주세요.")));
        }

        requirePriceUnit(dutch.startPrice());
        requirePriceUnit(dutch.floorPrice());

        if (dutch.startPrice() > c.faceValue()) {
            // 시작가만 막으면 이후 모든 시점의 가격이 정가 이하임이 수식으로 나온다.
            // 최저가와 계산 현재가는 정가와 비교하지 않는다(§2.2).
            throw priceExceedsFaceValue();
        }
        if (dutch.floorPrice() <= 0 || dutch.floorPrice() > dutch.startPrice()
                || dutch.stepAmount() < 1 || (dutch.stepIntervalSec() != null ? dutch.stepIntervalSec() < 1 : dutch.stepIntervalMin() < 1)) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "DUTCH_PARAMS_INVALID",
                    "더치옥션 조건을 다시 확인해 주세요.");
        }
    }

    /**
     * 1,000의 배수이고 1,000 이상({@code LIST-PRICE-006}).
     *
     * <p>하락폭에는 이 눈금을 걸지 않는다 — 최저가가 눈금과 하한을 지키면 계산 현재가가 그
     * 아래로 내려가지 않으므로 모든 시점의 단가가 1,000원 이상임이 이미 보장된다(§2.2).
     */
    private void requirePriceUnit(int price) {
        if (price < PRICE_STEP || price % PRICE_STEP != 0) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "PRICE_UNIT_INVALID",
                    "가격은 1,000원 단위로 입력해 주세요.");
        }
    }

    private void validateDescription(Candidate c) {
        validateDescription(c.description());
        requireLength(c.seatGrade(), 30, "seatGrade");
        requireLength(c.zone(), 30, "zone");
        requireCommaFreeZone(c.zone());
        requireLength(c.rowNo(), 20, "rowNo");
    }

    /**
     * 구역명에는 쉼표를 넣을 수 없다({@code LIST-REG-004}).
     *
     * <p>글자 종류를 좁히려는 규칙이 아니다 — 구역 표기는 공연장마다 다르고({@code 가/나/다},
     * {@code A/B/C}, {@code 201·202}) 그 다양함을 좁히면 실제 자리를 적을 수 없게 된다. 쉼표
     * 하나만 막는 이유는 <b>자동구매 구역 조건의 구분자가 쉼표</b>라서다({@code AP-REG-009}).
     * 쉼표가 든 구역으로 매물을 올리면 그 자리는 어떤 구매자도 조건으로 적을 수 없는, 자동구매에
     * 영원히 잡히지 않는 매물이 된다.
     */
    private static void requireCommaFreeZone(String zone) {
        if (zone != null && zone.contains(",")) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "zone", "ZONE_COMMA_NOT_ALLOWED", "구역명에는 쉼표를 쓸 수 없어요.")));
        }
    }

    public void validateDescription(String description) {
        if (description != null && description.length() > MAX_DESCRIPTION_LENGTH) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "description", "DESCRIPTION_TOO_LONG", "설명은 1000자 이하로 입력해 주세요.")));
        }
    }

    private static void requireLength(String value, int max, String field) {
        if (value != null && value.length() > max) {
            throw ApiException.validation(List.of(new FieldErrorItem(field, "TOO_LONG", "입력 길이를 확인해 주세요.")));
        }
    }

    private static void requireNumbers(List<Integer> values, String field) {
        if (values.stream().anyMatch(value -> value == null)) {
            throw ApiException.validation(List.of(new FieldErrorItem(field, "REQUIRED", "번호를 입력해 주세요.")));
        }
        if (values.stream().anyMatch(value -> value < 1)) {
            throw ApiException.validation(List.of(new FieldErrorItem(field, "RANGE", "번호는 1 이상이어야 합니다.")));
        }
    }

    private static ApiException priceExceedsFaceValue() {
        return ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "PRICE_EXCEEDS_FACE_VALUE",
                "정가보다 비싸게 팔 수 없습니다.");
    }

    private static ApiException seatFieldsNotAllowed(String field) {
        return ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "SEAT_FIELDS_NOT_ALLOWED",
                "이 좌석유형에는 " + field + " 항목을 쓸 수 없습니다.");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 검증 대상 최종 상태 한 벌.
     *
     * @param present    요청에 <b>실제로 실린</b> 필드 이름. 금지 필드 판정이 쓴다
     * @param faceValue  §2.1로 확정된 정가. 파싱 실패 공연에서 판매자가 빼면 {@code null}
     */
    public record Candidate(
            String type,
            Integer quantity,
            String seatType,
            String seatGrade,
            Integer floor,
            String zone,
            String rowNo,
            List<Integer> entryNo,
            List<Integer> seatNumbers,
            boolean sellerAttestedAdjacent,
            List<String> delivery,
            Integer price,
            Integer faceValue,
            boolean negotiable,
            String description,
            DutchCandidate dutch,
            Set<String> present) {

        public Candidate {
            present = present == null ? Set.of() : Set.copyOf(present);
        }
    }

    /** 더치 조건. 필드가 하나라도 비면 422이므로 전부 래퍼 타입이다. */
    public record DutchCandidate(
            Integer startPrice,
            Integer floorPrice,
            Integer stepAmount,
            Integer stepIntervalMin,
            Instant startedAt, Integer stepIntervalSec) {
        public DutchCandidate(Integer startPrice, Integer floorPrice, Integer stepAmount, Integer stepIntervalMin, Instant startedAt) {
            this(startPrice, floorPrice, stepAmount, stepIntervalMin, startedAt, null);
        }
    }
}
