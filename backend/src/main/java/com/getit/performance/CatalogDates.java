package com.getit.performance;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;

/** 공연 조회의 날짜 파라미터({@code YYYY-MM-DD}). */
final class CatalogDates {

    /**
     * {@link LocalDate#parse(CharSequence)}를 그대로 쓰지 않는다. ISO 파서는 {@code +999999999-12-31}도 받아서, 끝 날짜에
     * 하루를 더하는 순간 넘쳐 500이 난다. 연도를 네 자리로 고정한다.
     */
    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private CatalogDates() {
    }

    /** @throws DateTimeParseException 형식이 다르거나 없는 날짜일 때 */
    static LocalDate parse(String raw) {
        if (raw.length() != 10) {
            throw new DateTimeParseException("YYYY-MM-DD가 아니다", raw, 0);
        }
        return LocalDate.parse(raw, FORMAT);
    }
}
