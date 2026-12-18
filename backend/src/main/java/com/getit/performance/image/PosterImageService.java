package com.getit.performance.image;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.error.FieldErrorItem;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 외부 원본 포스터를 화면 크기에 맞게 변환하고 디스크에 캐시한다(PERF-POSTER-001~004).
 *
 * <p>캐시 키는 원본 URL을 {@link #canonical(URI)}로 정규화한 값이다. 같은 KOPIS 포스터가 DB에는
 * {@code https://www.kopis.or.kr/…}, 화면 요청에는 {@code http://www.kopis.or.kr/…}로 와서 키가 갈렸고,
 * 그 탓에 사전 생성분이 실제 요청에 한 번도 쓰이지 않았다.
 */
@Service
public class PosterImageService {
    private static final Logger log = LoggerFactory.getLogger(PosterImageService.class);
    private static final Set<Integer> WIDTHS = Set.of(96, 160, 240, 320, 480, 640, 960);
    private static final long MAX_PIXELS = 50_000_000L;
    /** 상한을 넘으면 이 비율까지 줄인다. 상한 바로 아래에서 멈추면 다음 한 장마다 다시 정리가 돈다. */
    private static final double EVICT_TO = 0.8;
    /** 캐시 적중 때 수정 시각을 갱신하는 최소 간격. 매 요청마다 쓰면 읽기가 디스크 쓰기가 된다. */
    private static final Duration TOUCH_INTERVAL = Duration.ofHours(1);
    private final PosterImageProperties properties;
    private final Path root;
    private final SourceFetcher fetcher;
    /**
     * 키별 잠금. {@code synchronized}가 아니라 {@link ReentrantLock}인 이유: 이 잠금 안에서 원본을
     * 내려받는다(최대 4+12초). JDK 21에서 가상 스레드가 {@code synchronized} 안에서 막히면 캐리어
     * 스레드(= vCPU 수)까지 고정된다. 새 포스터 몇 장이 동시에 캐시를 놓치면 앱의 모든 요청이 멈췄다.
     */
    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    /**
     * 동시 디코딩 상한. 원본은 최대 5천만 화소라 한 장이 힙 150~200MB를 쓴다. 상한이 없으면 새 공연이
     * 한꺼번에 올라온 직후 홈 화면 요청만으로 힙이 바닥난다.
     */
    private final Semaphore transcodeSlots =
            new Semaphore(Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
    private static final long TRANSCODE_WAIT_SECONDS = 15;
    /** 캐시 디렉터리 총 바이트. 첫 쓰기 때 한 번 세고 이후에는 쓰기·정리로만 갱신한다. -1이면 아직 세지 않았다. */
    private final AtomicLong cacheBytes = new AtomicLong(-1);
    private final ReentrantLock evictLock = new ReentrantLock();

    /** 원본 다운로드. 테스트가 네트워크 없이 원본을 넣을 수 있게 떼어 둔다. */
    interface SourceFetcher {
        byte[] fetch(URI uri, int maxBytes);
    }

    @Autowired
    public PosterImageService(PosterImageProperties properties) {
        this(properties, httpFetcher());
    }

    PosterImageService(PosterImageProperties properties, SourceFetcher fetcher) {
        this.properties = properties;
        this.root = Path.of(properties.cacheDir()).toAbsolutePath().normalize();
        this.fetcher = fetcher;
    }

    public CachedPoster read(String source, int width, String format) {
        // 값 부적합은 422다(escrow-order-requirements §1.2). 세 칸을 한 번에 검사해 모두 알려 준다.
        List<FieldErrorItem> errors = new ArrayList<>();
        URI uri = validateUri(source, errors);
        if (!WIDTHS.contains(width)) {
            errors.add(new FieldErrorItem("width", "WIDTH_NOT_SUPPORTED", "지원하는 이미지 폭이 아닙니다."));
        }
        String normalizedFormat = format == null ? null : switch (format.toLowerCase()) {
            case "webp" -> "webp";
            case "jpeg", "jpg" -> "jpg";
            default -> null;
        };
        if (normalizedFormat == null) {
            errors.add(new FieldErrorItem("format", "FORMAT_NOT_SUPPORTED", "지원하는 이미지 형식이 아닙니다."));
        }
        if (!errors.isEmpty()) throw ApiException.validation(errors);
        String key = sha256(uri.toASCIIString() + "|" + width + "|" + normalizedFormat);
        Path target = root.resolve(key.substring(0, 2)).resolve(key + "." + normalizedFormat);
        if (Files.isRegularFile(target)) {
            touch(target);
        } else {
            ReentrantLock lock = locks.computeIfAbsent("variant:" + key, ignored -> new ReentrantLock());
            lock.lock();
            try {
                if (!Files.isRegularFile(target)) create(uri, width, normalizedFormat, target);
            } finally {
                lock.unlock();
                locks.remove("variant:" + key, lock);
            }
        }
        return new CachedPoster(new FileSystemResource(target), normalizedFormat, '"' + key + '"');
    }

    /**
     * 배너 후보를 사용자 요청 전에 준비한다. 한 장 실패가 나머지 캐시 준비를 막지 않는다.
     * 형식은 화면이 실제로 요청하는 JPEG이다 — WebP로 만들어 두면 JPEG 요청과 키가 달라 쓰이지 않는다.
     */
    public void prewarm(String source, int... widths) {
        for (int width : widths) {
            try {
                read(source, width, "jpeg");
            } catch (RuntimeException e) {
                log.warn("포스터 썸네일 사전 생성 실패: width={}, source={}", width, source, e);
            }
        }
    }

    private void create(URI uri, int width, String format, Path target) {
        byte[] source = readSource(uri);
        try {
            if (!transcodeSlots.tryAcquire(TRANSCODE_WAIT_SECONDS, TimeUnit.SECONDS)) throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
        try {
            transcode(uri, source, width, format, target);
        } finally {
            transcodeSlots.release();
        }
    }

    private void transcode(URI uri, byte[] source, int width, String format, Path target) {
        BufferedImage image = decode(source);
        if (image == null) {
            // 이 변경 전에 저장된 깨진 원본일 수 있다. 지워 두면 다음 요청이 다시 받는다.
            deleteSource(uri);
            throw unavailable();
        }
        int targetWidth = Math.min(width, image.getWidth());
        int targetHeight = Math.max(1, Math.round((float) image.getHeight() * targetWidth / image.getWidth()));
        BufferedImage resized = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = resized.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, targetWidth, targetHeight);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.drawImage(image, 0, 0, targetWidth, targetHeight, null);
        graphics.dispose();

        try {
            writeAtomically(target, encode(resized, format), "poster-");
        } catch (IOException e) {
            throw ApiException.of(ErrorCode.INTERNAL_ERROR);
        }
    }

    /** 폭별 변환이 동시에 시작돼도 큰 원본은 URL당 한 번만 받고 디스크에서 공유한다. */
    private byte[] readSource(URI uri) {
        Path sourcePath = sourcePath(uri);
        String sourceKey = sourcePath.getFileName().toString();
        if (!Files.isRegularFile(sourcePath)) {
            ReentrantLock lock = locks.computeIfAbsent("source:" + sourceKey, ignored -> new ReentrantLock());
            lock.lock();
            try {
                if (!Files.isRegularFile(sourcePath)) {
                    byte[] bytes = fetcher.fetch(downloadUri(uri), properties.maxSourceBytes());
                    // 이미지로 읽히는 원본만 남긴다. 2xx로 온 HTML 오류 페이지를 저장하면 그 URL은
                    // 이후 모든 요청이 디코딩에 실패해 502로 굳었다(PERF-POSTER-003).
                    if (!readable(bytes)) throw unavailable();
                    storeSource(sourcePath, bytes);
                }
            } finally {
                lock.unlock();
                locks.remove("source:" + sourceKey, lock);
            }
        }
        try {
            return Files.readAllBytes(sourcePath);
        } catch (IOException e) {
            throw ApiException.of(ErrorCode.INTERNAL_ERROR);
        }
    }

    private Path sourcePath(URI uri) {
        String sourceKey = sha256(uri.toASCIIString());
        return root.resolve("original").resolve(sourceKey.substring(0, 2)).resolve(sourceKey + ".img");
    }

    private void deleteSource(URI uri) {
        Path path = sourcePath(uri);
        try {
            long size = Files.size(path);
            if (Files.deleteIfExists(path)) cacheBytes.getAndUpdate(total -> total < 0 ? total : total - size);
        } catch (IOException ignored) {
            // 이미 없거나 지울 수 없으면 다음 요청이 같은 길을 다시 탄다.
        }
    }

    private void storeSource(Path target, byte[] bytes) {
        try {
            writeAtomically(target, bytes, "source-");
        } catch (IOException e) {
            throw ApiException.of(ErrorCode.INTERNAL_ERROR);
        }
    }

    /** 임시 파일에 쓰고 옮긴다. 옮긴 뒤 캐시 총량을 더하고 상한을 넘었으면 정리한다. */
    private void writeAtomically(Path target, byte[] bytes, String prefix) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), prefix, ".tmp");
        Files.write(temporary, bytes);
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicMoveUnsupported) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
        if (cacheBytes.get() < 0) cacheBytes.compareAndSet(-1, measure());
        else cacheBytes.addAndGet(bytes.length);
        if (cacheBytes.get() > properties.maxCacheBytes()) evict(target);
    }

    /**
     * 수정 시각이 오래된 파일부터 지워 상한의 {@link #EVICT_TO}까지 줄인다. 적중할 때 수정 시각을
     * 갱신하므로({@link #touch}) 오래 안 쓴 파일이 먼저 나간다. 익명 요청이 허용 호스트의 임의 경로 ×
     * 폭 × 형식으로 디스크를 채울 수 있어 상한이 필요하다. 방금 쓴 파일({@code keep})은 지우지 않는다 —
     * 이 요청이 곧 그 파일을 응답으로 내보낸다.
     */
    private void evict(Path keep) {
        evictLock.lock();
        try {
            if (cacheBytes.get() <= properties.maxCacheBytes()) return;
            List<Path> files = cachedFiles();
            files.sort(Comparator.comparing(PosterImageService::modified));
            long total = files.stream().mapToLong(PosterImageService::size).sum();
            long goal = (long) (properties.maxCacheBytes() * EVICT_TO);
            for (Path file : files) {
                if (total <= goal) break;
                if (file.equals(keep)) continue;
                long size = size(file);
                try {
                    if (Files.deleteIfExists(file)) total -= size;
                } catch (IOException e) {
                    log.warn("포스터 캐시 정리 실패: {}", file, e);
                }
            }
            cacheBytes.set(total);
        } finally {
            evictLock.unlock();
        }
    }

    private long measure() {
        return cachedFiles().stream().mapToLong(PosterImageService::size).sum();
    }

    private List<Path> cachedFiles() {
        if (!Files.isDirectory(root)) return new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            return new ArrayList<>(walk.filter(Files::isRegularFile)
                    .filter(path -> !path.getFileName().toString().endsWith(".tmp")).toList());
        } catch (IOException e) {
            return new ArrayList<>();
        }
    }

    private static long size(Path path) {
        try { return Files.size(path); } catch (IOException e) { return 0; }
    }

    private static FileTime modified(Path path) {
        try { return Files.getLastModifiedTime(path); } catch (IOException e) { return FileTime.fromMillis(0); }
    }

    private static void touch(Path path) {
        try {
            Instant now = Instant.now();
            if (Files.getLastModifiedTime(path).toInstant().isBefore(now.minus(TOUCH_INTERVAL))) {
                Files.setLastModifiedTime(path, FileTime.from(now));
            }
        } catch (IOException ignored) {
            // 적중 기록은 정리 순서의 참고일 뿐이다.
        }
    }

    /** 헤더만 읽어 크기를 본다. 5천만 화소를 넘는 원본은 전체를 디코딩하기 전에 거른다. */
    private static boolean readable(byte[] bytes) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) return false;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return false;
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                long width = reader.getWidth(0), height = reader.getHeight(0);
                return width > 0 && height > 0 && width * height <= MAX_PIXELS;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static BufferedImage decode(byte[] bytes) {
        if (!readable(bytes)) return null;
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            return image == null || image.getWidth() <= 0 || image.getHeight() <= 0 ? null : image;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static SourceFetcher httpFetcher() {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return (uri, maxBytes) -> download(http, uri, maxBytes);
    }

    private static byte[] download(HttpClient http, URI uri, int maxBytes) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(12))
                .header("Accept", "image/avif,image/webp,image/gif,image/jpeg,image/png,*/*;q=0.8")
                .header("User-Agent", "KETIT-Poster-Proxy/1.0")
                .GET().build();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) throw unavailable();
                byte[] bytes = body.readNBytes(maxBytes + 1);
                if (bytes.length == 0 || bytes.length > maxBytes) throw unavailable();
                return bytes;
            }
        } catch (IOException e) {
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    /**
     * KOPIS 이미지 서버의 TLS 연결은 일부 배포 JVM에서 인증서 체인 검증에 실패한다.
     * 사용자가 입력한 임의 호스트가 아니라 사전에 허용한 KOPIS 호스트에 한해서만
     * 내부 다운로드를 HTTP로 전환한다. 외부에 노출되는 API와 브라우저 URL은 계속 HTTPS다.
     */
    static URI downloadUri(URI source) {
        String host = source.getHost();
        if ("https".equalsIgnoreCase(source.getScheme()) && host != null
                && ("www.kopis.or.kr".equalsIgnoreCase(host) || "kopis.or.kr".equalsIgnoreCase(host))) {
            try {
                return new URI("http", source.getUserInfo(), host, -1,
                        source.getPath(), source.getQuery(), source.getFragment());
            } catch (java.net.URISyntaxException e) {
                throw new IllegalArgumentException("KOPIS 포스터 주소를 변환할 수 없습니다.", e);
            }
        }
        return source;
    }

    private URI validateUri(String source, List<FieldErrorItem> errors) {
        try {
            URI uri = URI.create(source);
            String host = uri.getHost();
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || host == null || !properties.allowedHosts().contains(host.toLowerCase())
                    || uri.getUserInfo() != null || uri.getPort() != -1) {
                errors.add(new FieldErrorItem("url", "HOST_NOT_ALLOWED", "허용되지 않은 포스터 주소입니다."));
                return null;
            }
            return canonical(uri);
        } catch (IllegalArgumentException e) {
            errors.add(new FieldErrorItem("url", "INVALID_FORMAT", "포스터 주소 형식을 확인해 주세요."));
            return null;
        }
    }

    /**
     * 캐시 키에 쓰는 원본 주소. KOPIS 포스터는 스킴(http·https)과 호스트(www 유무)만 다른 같은 파일로
     * 들어온다 — DB 값과 화면이 보내는 값이 달라 키가 갈렸다. 둘을 {@code http://www.kopis.or.kr}로 모은다.
     * 내려받을 때도 KOPIS는 HTTP를 쓰므로({@link #downloadUri}) 이 표기가 곧 실제 요청 주소다.
     */
    static URI canonical(URI uri) {
        String host = uri.getHost();
        if (host == null || !("www.kopis.or.kr".equalsIgnoreCase(host) || "kopis.or.kr".equalsIgnoreCase(host))) return uri;
        try {
            return new URI("http", null, "www.kopis.or.kr", -1, uri.getPath(), uri.getQuery(), null);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("KOPIS 포스터 주소를 변환할 수 없습니다.", e);
        }
    }

    private static byte[] encode(BufferedImage image, String format) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName(format);
        if (!writers.hasNext()) throw ApiException.of(ErrorCode.INTERNAL_ERROR);
        ImageWriter writer = writers.next();
        try {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality("webp".equals(format) ? 0.78f : 0.82f);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ImageOutputStream output = ImageIO.createImageOutputStream(bytes)) {
                writer.setOutput(output);
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return bytes.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException unavailable() {
        return ApiException.of(HttpStatus.BAD_GATEWAY, "POSTER_SOURCE_UNAVAILABLE", "포스터 원본을 불러올 수 없습니다.");
    }

    public record CachedPoster(Resource resource, String format, String etag) {
        public String contentType() { return "webp".equals(format) ? "image/webp" : "image/jpeg"; }
    }
}
