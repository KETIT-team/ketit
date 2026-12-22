package com.getit.dispute;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 증빙 파일을 앱 서버 로컬 디스크에 저장한다. 정본은 order-api.md §5다.
 *
 * <h2>파일 이름을 서버가 정한다</h2>
 * 원본 파일 이름을 경로에 쓰지 않는다. {@code ../../etc/passwd} 같은 이름 하나로 저장 위치가
 * 루트 밖으로 나가고, 같은 이름 두 개가 서로를 덮어쓴다. 원본 이름은 <b>DB 컬럼에만</b>
 * 남기고 표시할 때만 쓴다.
 *
 * <p>분쟁별 디렉터리로 나누는 이유는 한 디렉터리에 파일이 수십만 개 쌓이면 파일시스템 조회가
 * 느려지기 때문이다.
 *
 * <p><b>로컬 디스크는 단일 인스턴스 전제다.</b> 인스턴스를 늘리면 다른 서버가 받은 파일을
 * 읽지 못한다. 그때는 오브젝트 스토리지로 옮겨야 하며, 그 교체 지점을 이 클래스 하나로
 * 좁혀 두었다.
 */
@Component
public class EvidenceStorage {

    private static final Logger log = LoggerFactory.getLogger(EvidenceStorage.class);

    private final Path root;

    public EvidenceStorage(@Value("${getit.evidence.root:./data/evidence}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    /**
     * 파일 하나를 저장하고 상대 경로를 돌려준다.
     *
     * <p>DB에 절대 경로를 넣지 않는 이유는 배포 경로가 바뀌면 기존 행이 전부 가리키는 곳을
     * 잃기 때문이다. 루트는 설정으로 바뀔 수 있고 저장된 값은 그에 상대적이다.
     */
    public String store(Long disputeId, MultipartFile part, String mimeType) {
        Path directory = root.resolve(String.valueOf(disputeId));
        String fileName = UUID.randomUUID() + extensionFor(mimeType);
        Path target = directory.resolve(fileName);

        try {
            Files.createDirectories(directory);
            try (InputStream in = part.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("증빙 파일을 저장하지 못했습니다.", e);
        }
        return disputeId + "/" + fileName;
    }

    /** 저장된 상대 경로를 실제 파일로 푼다. */
    public Path resolve(String storedPath) {
        Path resolved = root.resolve(storedPath).normalize();
        if (!resolved.startsWith(root)) {
            // DB 값이 오염됐다는 뜻이다. 조용히 읽어 주지 않는다.
            throw new IllegalStateException("증빙 경로가 저장 루트를 벗어났습니다: " + storedPath);
        }
        return resolved;
    }

    /**
     * 접수가 되돌아갔을 때 이미 쓴 파일을 지운다. 어느 분쟁에도 매달리지 않은 개인 사진을 남기지 않기 위해서다.
     */
    public void deleteQuietly(String storedPath) {
        try {
            Files.deleteIfExists(resolve(storedPath));
        } catch (IOException | RuntimeException e) {
            log.warn("증빙 파일 정리에 실패했다. path={}", storedPath, e);
        }
    }

    private static String extensionFor(String mimeType) {
        return switch (mimeType) {
            case EvidenceValidator.JPEG -> ".jpg";
            case EvidenceValidator.PNG -> ".png";
            case EvidenceValidator.MP4 -> ".mp4";
            default -> "";
        };
    }
}
