package com.getit.search;

import static com.getit.listing.ListingValidator.MAX_FLOOR;
import static com.getit.listing.ListingValidator.MIN_FLOOR;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** SRCH-BOT-005/006: 모델이 지켜도 서버가 열아홉 슬롯을 다시 엄격하게 검증한다. */
record SearchChatSlots(String performanceQuery, LocalDate dateFrom, LocalDate dateTo, String time,
        List<String> seatTypes, List<String> seatGrades, List<Integer> floors, List<String> zones,
        Integer maxFrontNumber, Integer quantity, boolean adjacentOnly, List<String> deliveryMethods,
        List<String> genres, String keyword, String themeQuery, Integer maxUnitPrice, Integer viewerAge, String sort,
        List<String> unsupportedExpressions) {
    private static final Set<String> TIMES = Set.of("MORNING", "AFTERNOON", "EVENING");
    private static final Set<String> SEATS = Set.of("RESERVED", "STANDING");
    private static final Set<String> DELIVERY = Set.of("PIN", "ONSITE", "SHIPPING", "OTHER");
    static final Map<String, Object> SCHEMA = schema();

    static SearchChatSlots parse(JsonNode json) {
        @SuppressWarnings("unchecked")
        Set<String> keys = ((Map<String, Object>) SCHEMA.get("properties")).keySet();
        if (json == null || !json.isObject() || json.size() != keys.size()
                || json.properties().stream().anyMatch(e -> !keys.contains(e.getKey()))) {
            throw invalid();
        }
        LocalDate from = date(json.get("dateFrom"));
        LocalDate to = date(json.get("dateTo"));
        if (from != null && to != null && from.isAfter(to)) throw invalid();
        if (!json.get("adjacentOnly").isBoolean()) throw invalid();
        return new SearchChatSlots(string(json.get("performanceQuery"), 100, null), from, to,
                string(json.get("time"), 100, TIMES), strings(json.get("seatTypes"), 30, SEATS),
                strings(json.get("seatGrades"), 30, null), floors(json.get("floors")),
                strings(json.get("zones"), 30, null), integer(json.get("maxFrontNumber")),
                integer(json.get("quantity")), json.get("adjacentOnly").asBoolean(),
                strings(json.get("deliveryMethods"), 30, DELIVERY),
                // SRCH-FLT-010: enum이 아니므로 허용값 집합을 걸지 않는다. 실재 여부는 4단계 DB 대조가 판정한다.
                strings(json.get("genres"), 50, null), string(json.get("keyword"), 100, null),
                // SRCH-BOT-022: 줄거리·분위기·주제. 값은 서버가 공연 집합으로 해석한다.
                string(json.get("themeQuery"), 100, null),
                // SRCH-BOT-014: 금액이 있는 상한만 장당 원 단위로 온다.
                integer(json.get("maxUnitPrice")),
                // SRCH-BOT-025: 관람자 나이(만). 나이를 말하지 않은 "아이"는 프롬프트가 정한 기본값이 온다.
                integer(json.get("viewerAge")),
                requiredString(json.get("sort"), 30, Set.of("PRICE_ASC")),
                strings(json.get("unsupportedExpressions"), 50, null));
    }

    private static String string(JsonNode node, int max, Set<String> allowed) {
        if (node == null) throw invalid();
        if (node.isNull()) return null;
        return requiredString(node, max, allowed);
    }

    private static String requiredString(JsonNode node, int max, Set<String> allowed) {
        if (node == null || !node.isString()) throw invalid();
        String text = node.asString();
        if (text.isBlank() || text.codePointCount(0, text.length()) > max
                || (allowed != null && !allowed.contains(text))) throw invalid();
        return text;
    }

    private static List<String> strings(JsonNode node, int max, Set<String> allowed) {
        if (!node.isArray()) throw invalid();
        return node.valueStream().map(n -> requiredString(n, max, allowed)).distinct().toList();
    }

    private static Integer integer(JsonNode node) {
        return node.isNull() ? null : integer(node, 1, Integer.MAX_VALUE);
    }

    private static int integer(JsonNode node, int min, int max) {
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.asInt() < min || node.asInt() > max) throw invalid();
        return node.asInt();
    }

    private static List<Integer> floors(JsonNode node) {
        if (!node.isArray()) throw invalid();
        return node.valueStream().map(v -> integer(v, MIN_FLOOR, MAX_FLOOR)).distinct().toList();
    }

    private static LocalDate date(JsonNode node) {
        String value = string(node, 10, null);
        if (value == null) return null;
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalid();
        LocalDate date = LocalDate.parse(value);
        if (date.getYear() < 1000) throw invalid();
        return date;
    }

    private static IllegalArgumentException invalid() {
        // 응답 원문을 예외 메시지에 싣지 않는다.
        return new IllegalArgumentException("Invalid search slots");
    }

    private static Map<String, Object> schema() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("performanceQuery", nullableString(100));
        p.put("dateFrom", Map.of("type", List.of("string", "null"), "format", "date"));
        p.put("dateTo", Map.of("type", List.of("string", "null"), "format", "date"));
        p.put("time", Map.of("anyOf", List.of(Map.of("type", "string", "enum", TIMES.stream().sorted().toList()), Map.of("type", "null"))));
        p.put("seatTypes", array(Map.of("type", "string", "enum", SEATS.stream().sorted().toList())));
        p.put("seatGrades", array(Map.of("type", "string", "minLength", 1, "maxLength", 30)));
        p.put("floors", array(Map.of("type", "integer", "minimum", MIN_FLOOR, "maximum", MAX_FLOOR)));
        p.put("zones", array(Map.of("type", "string", "minLength", 1, "maxLength", 30)));
        p.put("maxFrontNumber", Map.of("type", List.of("integer", "null"), "minimum", 1));
        p.put("quantity", Map.of("type", List.of("integer", "null"), "minimum", 1));
        p.put("adjacentOnly", Map.of("type", "boolean"));
        p.put("deliveryMethods", array(Map.of("type", "string", "enum", DELIVERY.stream().sorted().toList())));
        p.put("genres", array(Map.of("type", "string", "minLength", 1, "maxLength", 50)));
        p.put("keyword", nullableString(100));
        p.put("themeQuery", nullableString(100));
        p.put("maxUnitPrice", Map.of("type", List.of("integer", "null"), "minimum", 1));
        p.put("viewerAge", Map.of("type", List.of("integer", "null"), "minimum", 1));
        p.put("sort", Map.of("type", "string", "enum", List.of("PRICE_ASC")));
        p.put("unsupportedExpressions", array(Map.of("type", "string", "minLength", 1, "maxLength", 50)));
        return Map.of("type", "object", "properties", p, "required", List.copyOf(p.keySet()), "additionalProperties", false);
    }

    private static Map<String, Object> nullableString(int max) {
        return Map.of("type", List.of("string", "null"), "minLength", 1, "maxLength", max);
    }

    private static Map<String, Object> array(Map<String, Object> items) {
        return Map.of("type", "array", "items", items);
    }
}
