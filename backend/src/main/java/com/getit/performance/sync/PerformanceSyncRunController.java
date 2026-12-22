package com.getit.performance.sync;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.page.CursorPage;
import com.getit.performance.sync.dto.PerformanceSyncRunResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/performance-sync-runs")
@Tag(name = "공연 적재 관리", description = "KOPIS 야간 적재 실행 기록 조회 API")
@SecurityRequirement(name = "bearerAuth")
public class PerformanceSyncRunController {

    private static final Set<String> QUERY_PARAMETERS = Set.of("cursor", "limit");

    private final PerformanceSyncRunQueryService queryService;

    public PerformanceSyncRunController(PerformanceSyncRunQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping
    @Operation(summary = "KOPIS 적재 실행 기록 조회")
    public CursorPage<PerformanceSyncRunResponse> getRuns(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String limit,
            HttpServletRequest request) {
        boolean hasUnknown = request.getParameterMap().keySet().stream()
                .anyMatch(parameter -> !QUERY_PARAMETERS.contains(parameter));
        if (hasUnknown) {
            throw ApiException.of(ErrorCode.MALFORMED_REQUEST);
        }
        return queryService.getRuns(cursor, limit);
    }
}
