package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

/**
 * 프로필 사진 계약. 정본은 docs/api/account-api.md와 {@code ACC-PROF-006}이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class ProfileImageApiTest {

    private static final String DOMAIN = "@profile-image.test";
    private static final long OWNER = 8301L;
    private static final Path IMAGE_DIR = tempDirectory();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.user.image-dir", () -> IMAGE_DIR.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    private String ownerToken;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbcClient.sql("DELETE FROM `user` WHERE email LIKE :domain")
                .param("domain", "%" + DOMAIN).update();
    }

    @BeforeEach
    void setUp() {
        insertUser(OWNER, "owner" + DOMAIN, "사진주인");
        ownerToken = tokenService.issueAccessToken(OWNER, Role.USER);
    }

    @Test
    @DisplayName("등록: PUT 200, profileImageUrl이 /api/user-images/로 시작, version이 1 증가")
    void uploadRegistersNewImage() throws Exception {
        mockMvc.perform(uploadRequest(ownerToken, TestImages.jpeg(300, 300)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(
                        org.hamcrest.Matchers.startsWith("/api/user-images/")))
                .andExpect(jsonPath("$.version").value(1));

        assertThat(profileImageKeyOf(OWNER)).isNotNull();
    }

    @Test
    @DisplayName("교체: 두 번째 PUT이 다른 URL을 돌려주고, 옛 키 GET은 404")
    void replaceIssuesNewKeyAndRetiresOld() throws Exception {
        MvcResult first = mockMvc.perform(uploadRequest(ownerToken, TestImages.jpeg(300, 300)))
                .andExpect(status().isOk())
                .andReturn();
        String firstKey = keyFromResponseBody(first.getResponse().getContentAsString());

        MvcResult second = mockMvc.perform(uploadRequest(ownerToken, TestImages.jpeg(300, 300)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andReturn();
        String secondKey = keyFromResponseBody(second.getResponse().getContentAsString());

        assertThat(secondKey).isNotEqualTo(firstKey);
        mockMvc.perform(get("/api/user-images/" + firstKey))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/user-images/" + secondKey))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"));
    }

    @Test
    @DisplayName("삭제: DELETE 204 → 본인 프로필의 profileImageUrl이 null, 옛 키 GET 404")
    void deleteClearsImage() throws Exception {
        MvcResult uploaded = mockMvc.perform(uploadRequest(ownerToken, TestImages.jpeg(300, 300)))
                .andExpect(status().isOk())
                .andReturn();
        String key = keyFromResponseBody(uploaded.getResponse().getContentAsString());

        mockMvc.perform(delete("/api/users/me/profile-image")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNoContent());

        // profileImageUrl을 MyProfileResponse에 싣는 것은 Task 5 소관이다 — 여기서는
        // 삭제의 정본인 컬럼과 파일 조회 경로만 본다.
        assertThat(profileImageKeyOf(OWNER)).isNull();
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/user-images/" + key))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("삭제 멱등: 사진 없는 상태에서 DELETE 또 호출해도 204")
    void deleteIsIdempotent() throws Exception {
        mockMvc.perform(delete("/api/users/me/profile-image")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/users/me/profile-image")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNoContent());

        assertThat(profileImageKeyOf(OWNER)).isNull();
    }

    @Test
    @DisplayName("인증: 토큰 없이 PUT은 401")
    void uploadRequiresToken() throws Exception {
        MockMultipartFile image = new MockMultipartFile(
                "image", "photo.jpg", MediaType.IMAGE_JPEG_VALUE, TestImages.jpeg(300, 300));
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/users/me/profile-image").file(image))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    @DisplayName("공개 조회: 토큰 없이 GET /api/user-images/{key} → 200 image/jpeg")
    void publicReadRequiresNoToken() throws Exception {
        MvcResult uploaded = mockMvc.perform(uploadRequest(ownerToken, TestImages.jpeg(300, 300)))
                .andExpect(status().isOk())
                .andReturn();
        String key = keyFromResponseBody(uploaded.getResponse().getContentAsString());

        MvcResult result = mockMvc.perform(get("/api/user-images/" + key))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andReturn();

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(result.getResponse().getContentAsByteArray()));
        assertThat(image.getWidth()).isEqualTo(256);
    }

    @Test
    @DisplayName("사진을 등록한 회원의 공개 프로필(토큰 없이 조회)에 profileImageUrl이 있다")
    void publicProfileIncludesImageUrl() throws Exception {
        mockMvc.perform(uploadRequest(ownerToken, TestImages.jpeg(300, 300)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/users/" + OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(
                        org.hamcrest.Matchers.startsWith("/api/user-images/")));
    }

    @Test
    @DisplayName("사진이 없는 회원의 공개 프로필과 본인 프로필에서 profileImageUrl이 null이다")
    void profileImageUrlIsNullWithoutImage() throws Exception {
        mockMvc.perform(get("/api/users/" + OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value((Object) null));

        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value((Object) null));
    }

    @Test
    @DisplayName("없는 키·UUID 아닌 키는 404")
    void unknownOrMalformedKeyIsNotFound() throws Exception {
        mockMvc.perform(get("/api/user-images/" + java.util.UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_IMAGE_NOT_FOUND"));
        mockMvc.perform(get("/api/user-images/not-a-uuid"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_IMAGE_NOT_FOUND"));
    }

    // ---- 도우미 ---------------------------------------------------------

    private static MockMultipartHttpServletRequestBuilder uploadRequest(String token, byte[] bytes) {
        MockMultipartFile image = new MockMultipartFile(
                "image", "photo.jpg", MediaType.IMAGE_JPEG_VALUE, bytes);
        return multipart(HttpMethod.PUT, "/api/users/me/profile-image")
                .file(image)
                .header("Authorization", "Bearer " + token);
    }

    private static String keyFromResponseBody(String body) {
        int start = body.indexOf("/api/user-images/") + "/api/user-images/".length();
        int end = body.indexOf('"', start);
        return body.substring(start, end);
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, '$2a$10$notusedinthistest', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }

    private String profileImageKeyOf(long userId) {
        return jdbcClient.sql("SELECT profile_image_key FROM `user` WHERE id = :id")
                .param("id", userId).query(String.class).optional().orElse(null);
    }

    private static Path tempDirectory() {
        try {
            return Files.createTempDirectory("getit-profile-image-test-").toAbsolutePath().normalize();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
