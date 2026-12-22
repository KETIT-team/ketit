package com.getit.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 인증 경계. 어떤 경로가 토큰 없이 열려 있고 어떤 경로가 닫혀 있는지 고정한다.
 *
 * <p>공개 읽기 목록은 영역 문서들이 선언한다 — account-api.md §1.3, performance-catalog-api.md §2~§4,
 * listing-api.md §1, search-api.md §1.1. 와일드카드({@code /api/users/*})가 보호 경로
 * ({@code /api/users/me})를 삼키지 않는지가 이 테스트의 핵심이다.
 *
 * <p>아직 컨트롤러가 없으므로 열린 경로의 기대값은 200이 아니라 <b>404</b>다.
 * 중요한 것은 <b>401이 아니라는 것</b> — 시큐리티를 통과했다는 뜻이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PublicReadAccessTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Autowired
    private JwtTokenService tokenService;

    @Test
    @DisplayName("Swagger UI와 OpenAPI 문서는 토큰 없이 열려 있다")
    void swaggerIsPublic() throws Exception {
        mockMvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("GETIT API"))
                .andExpect(jsonPath("$.paths['/api/performances']").exists());
    }

    /** 같은 도메인의 Jenkins(8080)가 아직 http다. 이 헤더가 나가면 다녀간 브라우저는 1년 동안 거기 들어가지 못한다. */
    @Test
    @DisplayName("https 응답에 Strict-Transport-Security를 싣지 않는다")
    void doesNotForceHttpsOnTheWholeHost() throws Exception {
        mockMvc.perform(get("/api/search/filter-options").secure(true))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Strict-Transport-Security"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    @DisplayName("공연 조회는 토큰 없이 열려 있다")
    void performancesArePublic() throws Exception {
        mockMvc.perform(get("/api/performances")).andExpect(status().isOk());
        mockMvc.perform(get("/api/performances/101")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/performances/101/seat-grades")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/performances/101/sessions")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("공개 프로필과 리뷰는 토큰 없이 열려 있다")
    void publicProfileIsPublic() throws Exception {
        mockMvc.perform(get("/api/users/42")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/users/42/reviews")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("매물 상세와 검색은 토큰 없이 열려 있다")
    void listingDetailAndSearchArePublic() throws Exception {
        mockMvc.perform(get("/api/listings/500")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/search/listings")).andExpect(status().isOk());
        mockMvc.perform(get("/api/search/filter-options")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("공개 읽기도 전달된 잘못된 토큰은 익명으로 취급하지 않는다")
    void publicReadsRejectInvalidOptionalAuthorization() throws Exception {
        for (String path : java.util.List.of("/api/search/listings", "/api/search/filter-options", "/api/performances")) {
            for (String authorization : java.util.List.of("Bearer invalid", "Bearer ", "Basic invalid")) {
                mockMvc.perform(get(path).header("Authorization", authorization))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
            }
        }
    }

    @Test
    @DisplayName("공개 와일드카드가 본인 전용 경로를 삼키지 않는다")
    void wildcardsDoNotLeakOwnResources() throws Exception {
        // /api/users/* 에 걸리지만 본인 전용이다.
        mockMvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        // /api/listings/* 에 걸리지만 판매자 본인 목록이다.
        mockMvc.perform(get("/api/listings/mine")).andExpect(status().isUnauthorized());
        // 제재 이력은 공개 프로필 경계 밖이다.
        mockMvc.perform(get("/api/users/42/violations")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("검색 챗봇은 공개가 아니다")
    void searchChatRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/search/chat")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("공개 읽기는 GET에만 열린다")
    void onlyGetIsPublic() throws Exception {
        mockMvc.perform(post("/api/performances")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/listings")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("거래·주문 경로는 토큰을 요구한다 (ACC-AUTH-004)")
    void tradePathsRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/orders"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mockMvc.perform(get("/api/automatic-purchases")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/payment-methods")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("관리자 경로는 미인증이면 401이다")
    void adminPathsRejectAnonymous() throws Exception {
        mockMvc.perform(get("/api/admin/disputes")).andExpect(status().isUnauthorized());
    }

    /**
     * 토큰 없이 열린 경로의 전부. 새 컨트롤러가 실수로 열리면 여기서 걸린다 — 일부러 여는 것이라면 이 목록에 적는다.
     */
    private static final Set<String> OPEN_WITHOUT_TOKEN = Set.of(
            "POST /api/auth/signup", "POST /api/auth/login", "POST /api/auth/refresh", "POST /api/auth/logout",
            "POST /api/auth/password-reset", "POST /api/phone-verifications",
            "POST /api/phone-verifications/{phoneVerificationId}/check",
            "GET /api/home/dutch-listings", "GET /api/home/recent-listings", "GET /api/listings/{listingId}",
            "GET /api/performances", "GET /api/performances/genres", "GET /api/performances/lastcall",
            "GET /api/performances/lastcall/calendar", "GET /api/performances/popular",
            "GET /api/performances/popular/genres", "GET /api/performances/{performanceId}",
            "GET /api/performances/{performanceId}/listings", "GET /api/performances/{performanceId}/seat-grades",
            "GET /api/performances/{performanceId}/seat-options", "GET /api/performances/{performanceId}/seat-zones",
            "GET /api/performances/{performanceId}/sessions", "GET /api/poster-images",
            "GET /api/push/vapid-public-key", "GET /api/search/filter-options", "GET /api/search/listings",
            "GET /api/user-images/{key}", "GET /api/users/{userId}", "GET /api/users/{userId}/reviews");

    @Test
    @DisplayName("컨트롤러의 모든 경로 가운데 토큰 없이 열린 것은 정해 둔 목록뿐이다 (ACC-AUTH-004)")
    void everyOtherEndpointRequiresAToken() throws Exception {
        assertThat(endpointsAnswering(null, status -> status != 401)).isEqualTo(OPEN_WITHOUT_TOKEN);
    }

    @Test
    @DisplayName("관리자 경로는 모두 일반 회원에게 403이다 (ACC-AUTH-004)")
    void everyAdminEndpointRejectsMembers() throws Exception {
        String member = tokenService.issueAccessToken(1L, Role.USER);

        Set<String> forbidden = endpointsAnswering(member, status -> status == 403);

        assertThat(endpoints()).filteredOn(endpoint -> endpoint.contains(" /api/admin/"))
                .hasSizeGreaterThan(10).allMatch(forbidden::contains);
    }

    /** 본문 없이 불러 그 응답 코드가 조건에 맞는 경로. 인증은 본문보다 먼저 보므로 본문이 없어도 갈린다. */
    private Set<String> endpointsAnswering(String token, IntPredicate condition) throws Exception {
        Set<String> matched = new TreeSet<>();
        for (String endpoint : endpoints()) {
            String[] parts = endpoint.split(" ");
            var request = request(HttpMethod.valueOf(parts[0]), parts[1].replaceAll("\\{[^}]+}", "1"));
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            if (condition.test(mockMvc.perform(request).andReturn().getResponse().getStatus())) {
                matched.add(endpoint);
            }
        }
        return matched;
    }

    private Set<String> endpoints() {
        Set<String> all = new TreeSet<>();
        handlerMapping.getHandlerMethods().forEach((info, handler) -> {
            if (handler.getBeanType().getPackageName().startsWith("com.getit")) {
                info.getMethodsCondition().getMethods().forEach(method ->
                        info.getPatternValues().forEach(pattern -> all.add(method.name() + " " + pattern)));
            }
        });
        return all;
    }
}
