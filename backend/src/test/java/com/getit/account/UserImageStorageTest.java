package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.getit.common.error.ApiException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class UserImageStorageTest {

    @TempDir
    Path root;

    private UserImageStorage storage() {
        return new UserImageStorage(root.toString());
    }

    /**
     * 픽셀 상한 검증 전용. 브리프 원안(8000x8000 = 6400만 픽셀, 단색이라도 디코드 없이도 배열 할당이
     * 약 256MB)은 테스트 JVM을 흔들 수 있어, 작은 상한과 작은 이미지로 같은 경로(헤더만 읽고
     * 디코드 전에 거절)를 검증한다.
     */
    private UserImageStorage storageWithSmallPixelCap() {
        return new UserImageStorage(root.toString(), 100L);
    }

    /** 변환 자리를 미리 다 써 둔 저장소. 기다리지 않고 바로 포기하게 한다. */
    private UserImageStorage storageWithNoDecodeSlot() {
        return new UserImageStorage(root.toString(), UserImageStorage.MAX_PIXELS, 0, java.time.Duration.ZERO);
    }

    private static MockMultipartFile part(byte[] bytes) {
        return new MockMultipartFile("image", "photo.jpg", "image/jpeg", bytes);
    }

    @Test
    void 가로로_긴_사진을_정사각_256_JPEG로_저장한다() throws IOException {
        storage().store("key-1", part(TestImages.jpeg(800, 400)));

        Path saved = root.resolve("key-1.jpg");
        assertThat(saved).exists();
        BufferedImage written = ImageIO.read(saved.toFile());
        assertThat(written.getWidth()).isEqualTo(256);
        assertThat(written.getHeight()).isEqualTo(256);
    }

    @Test
    void JPEG_품질_설정이_실제로_적용된다() throws IOException {
        // 단색 이미지는 품질과 무관하게 거의 같은 크기로 압축되므로 품질 차이가 드러나지 않는다.
        // 노이즈로 채운 이미지라야 압축률 차이가 파일 크기 차이로 나타난다.
        BufferedImage noisy = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(42);
        for (int px = 0; px < 256; px++) {
            for (int py = 0; py < 256; py++) {
                noisy.setRGB(px, py, random.nextInt(0xFFFFFF));
            }
        }

        byte[] highQuality = UserImageStorage.encodeJpeg(noisy, 0.85f);
        byte[] lowQuality = UserImageStorage.encodeJpeg(noisy, 0.3f);

        // ImageIO.write(image, "jpg", out) 기본 라이터를 그대로 뒀다면 두 호출이 같은 기본
        // 품질(약 0.75)로 인코딩되어 크기 차이가 거의 없었을 것이다. 명시적으로 다른
        // CompressionQuality를 준 두 인코딩이 뚜렷이 다른 크기를 낸다는 것은 그 값이
        // 실제로 라이터에 전달되고 있다는 증거다.
        assertThat(highQuality.length).isGreaterThan(lowQuality.length * 2);
    }

    @Test
    void 알파가_있는_PNG의_투명부를_검게_두지_않는다() throws IOException {
        storage().store("key-2", part(TestImages.pngWithAlpha(300, 300)));

        BufferedImage written = ImageIO.read(root.resolve("key-2.jpg").toFile());
        assertThat(new java.awt.Color(written.getRGB(128, 128))).isEqualTo(java.awt.Color.WHITE);
    }

    @Test
    void 매직바이트가_이미지가_아니면_거절한다() {
        assertThatThrownBy(() -> storage().store("key-3", part("hello".getBytes())))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo("IMAGE_TYPE_NOT_ALLOWED");
    }

    @Test
    void 디코드에_실패하면_거절한다() {
        assertThatThrownBy(() -> storage().store("key-4", part(TestImages.truncatedJpeg())))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo("IMAGE_TYPE_NOT_ALLOWED");
    }

    @Test
    void 파일이_5MB를_넘으면_거절한다() {
        assertThatThrownBy(() -> storage().store("key-5", part(new byte[5 * 1024 * 1024 + 1])))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo("IMAGE_TOO_LARGE");
    }

    @Test
    void 헤더상_픽셀이_상한을_넘으면_디코드_전에_거절한다() throws IOException {
        // 상한 100픽셀, 이미지는 20x20=400픽셀. 값 자체가 아니라 "디코드 전에 헤더로 막는다"는
        // 경로를 확인하는 것이 목적이라 작은 수로도 충분하다.
        assertThatThrownBy(() -> storageWithSmallPixelCap().store("key-6", part(TestImages.jpeg(20, 20))))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo("IMAGE_TOO_LARGE");
    }

    @Test
    void 없는_키를_읽으면_404다() {
        assertThatThrownBy(() -> storage().read("missing"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo("NOT_FOUND");
    }

    @Test
    void 경로를_벗어나는_키를_거절한다() {
        assertThatThrownBy(() -> storage().read("../../etc/passwd"))
                .isInstanceOf(ApiException.class);
        // 1바이트짜리 payload는 매직바이트 검사에서 먼저 걸려 경로 검사를 확인하지 못한다
        // (브리프 원안의 결함). 경로 검사가 실제로 도는지 보려면 유효한 JPEG를 보내야 한다.
        assertThatThrownBy(() -> storage().store("../escape", part(TestImages.jpeg(10, 10))))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void 삭제는_없는_파일에도_조용하다() throws IOException {
        storage().deleteQuietly("never-existed");
        storage().store("key-7", part(TestImages.jpeg(300, 300)));
        storage().deleteQuietly("key-7");
        assertThat(Files.exists(root.resolve("key-7.jpg"))).isFalse();
    }

    @Test
    void 트랜잭션이_롤백되면_방금_쓴_파일을_지운다() throws IOException {
        TransactionSynchronizationManager.initSynchronization();
        try {
            storage().store("key-8", part(TestImages.jpeg(300, 300)));
            assertThat(root.resolve("key-8.jpg")).exists();

            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertThat(Files.exists(root.resolve("key-8.jpg"))).isFalse();
    }

    @Test
    void 활성_트랜잭션이_없으면_파일이_그대로_남는다() throws IOException {
        assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();

        storage().store("key-9", part(TestImages.jpeg(300, 300)));

        assertThat(Files.exists(root.resolve("key-9.jpg"))).isTrue();
    }

    @Test
    void 큰_사진은_해상도를_줄여_디코드한다() throws IOException {
        // 저장물은 256px인데 5천만 화소 원본을 다 풀면 한 장에 힙 200MB다. 짧은 변이 512px 이상 남게만 솎는다.
        byte[] png = png(new BufferedImage(3000, 2000, BufferedImage.TYPE_INT_RGB));

        BufferedImage decoded = storage().decode(png);

        assertThat(decoded.getHeight()).isBetween(2 * UserImageStorage.SIZE, 1999);
        assertThat(decoded.getWidth()).isLessThan(3000);
    }

    @Test
    void 작은_사진은_그대로_디코드한다() throws IOException {
        byte[] png = png(new BufferedImage(600, 400, BufferedImage.TYPE_INT_RGB));

        BufferedImage decoded = storage().decode(png);

        assertThat(decoded.getWidth()).isEqualTo(600);
        assertThat(decoded.getHeight()).isEqualTo(400);
    }

    @Test
    void 변환_자리가_없으면_503으로_거절하고_파일을_쓰지_않는다() throws IOException {
        byte[] png = png(new BufferedImage(300, 300, BufferedImage.TYPE_INT_RGB));

        assertThatThrownBy(() -> storageWithNoDecodeSlot().store("busy-key", part(png)))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    assertThat(((ApiException) e).status().value()).isEqualTo(503);
                    assertThat(((ApiException) e).code()).isEqualTo("IMAGE_PROCESSING_BUSY");
                });
        assertThat(Files.exists(root.resolve("busy-key.jpg"))).isFalse();
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
