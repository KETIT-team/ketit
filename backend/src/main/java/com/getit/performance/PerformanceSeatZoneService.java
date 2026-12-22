package com.getit.performance;

import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.performance.dto.SeatZoneResponse;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PerformanceSeatZoneService {

    private static final int MAX_ZONES = 100;
    private static final int MAX_NAME_LENGTH = 30;

    private final PerformanceRepository performanceRepository;
    private final PerformanceSeatZoneRepository seatZoneRepository;

    public PerformanceSeatZoneService(PerformanceRepository performanceRepository,
            PerformanceSeatZoneRepository seatZoneRepository) {
        this.performanceRepository = performanceRepository;
        this.seatZoneRepository = seatZoneRepository;
    }

    @Transactional(readOnly = true)
    public SeatZoneResponse get(long performanceId) {
        requirePerformance(performanceId);
        return new SeatZoneResponse(performanceId, seatZoneRepository.findNames(performanceId));
    }

    @Transactional
    public SeatZoneResponse replace(long performanceId, List<String> rawZones) {
        requirePerformance(performanceId);
        List<String> zones = normalize(rawZones);
        seatZoneRepository.replace(performanceId, zones);
        return new SeatZoneResponse(performanceId, zones);
    }

    private void requirePerformance(long performanceId) {
        if (!performanceRepository.existsById(performanceId)) {
            throw PerformanceErrors.performanceNotFound();
        }
    }

    private List<String> normalize(List<String> rawZones) {
        List<FieldErrorItem> errors = new ArrayList<>();
        if (rawZones == null) {
            errors.add(new FieldErrorItem("zones", "REQUIRED", "구역 목록을 입력해 주세요."));
        } else if (rawZones.size() > MAX_ZONES) {
            errors.add(new FieldErrorItem("zones", "TOO_MANY", "구역은 100개까지 등록할 수 있어요."));
        }
        if (!errors.isEmpty()) throw ApiException.validation(errors);

        List<String> zones = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : rawZones) {
            String name = raw == null ? "" : raw.trim();
            if (name.isEmpty()) errors.add(new FieldErrorItem("zones", "BLANK", "빈 구역명은 등록할 수 없어요."));
            else if (name.length() > MAX_NAME_LENGTH) errors.add(new FieldErrorItem("zones", "TOO_LONG", "구역명은 30자까지 입력할 수 있어요."));
            else if (name.contains(",")) errors.add(new FieldErrorItem("zones", "COMMA", "구역명에는 쉼표를 쓸 수 없어요."));
            // 유니크 인덱스가 대소문자를 구분하지 않는다. 여기서도 그렇게 보지 않으면 저장할 때 409가 난다.
            else if (!seen.add(name.toLowerCase(Locale.ROOT))) errors.add(new FieldErrorItem("zones", "DUPLICATE", "같은 구역명을 중복 등록할 수 없어요."));
            else zones.add(name);
        }
        if (!errors.isEmpty()) throw ApiException.validation(errors);
        return List.copyOf(zones);
    }
}
