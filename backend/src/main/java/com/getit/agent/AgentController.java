package com.getit.agent;

import com.getit.agent.dto.AgentResponse;
import com.getit.agent.dto.AgentStateResponse;
import com.getit.agent.dto.CreateAgentRequest;
import com.getit.agent.dto.ExtendAgentRequest;
import com.getit.agent.dto.HiddenAgentsResponse;
import com.getit.agent.dto.RecreateAgentRequest;
import com.getit.agent.dto.UpdateAgentRequest;
import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.idempotency.Idempotent;
import com.getit.common.page.CursorPage;
import com.getit.common.page.CursorPageRequest;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 자동구매 에이전트 API. 계약의 정본은 docs/api/trade-api.md §3이다.
 *
 * <p>아홉 경로 전부 인증이 필요하며 본인 소유 에이전트만 다룬다.
 *
 * <p>{@code Idempotency-Key}는 <b>생성 두 경로에만</b> 붙는다. 나머지는 외부 호출이 없어
 * 요구하지 않는다(§1.6). 대신 변경 세 경로가 {@code version}을 요구한다.
 *
 * <p>일시정지 경로({@code /pause})는 만들지 않는다 — 존재하지 않는 기능이라 404여야 한다
 * ({@code AP-REG-006}).
 */
@RestController
@RequestMapping("/api/automatic-purchases")
public class AgentController {

    private final AgentService agentService;
    private final AgentRegistrationService registrationService;

    public AgentController(AgentService agentService, AgentRegistrationService registrationService) {
        this.agentService = agentService;
        this.registrationService = registrationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Idempotent(operation = "CREATE_AUTOMATIC_PURCHASE", resourceType = "AGENT")
    public AgentResponse register(@RequestBody CreateAgentRequest request) {
        return registrationService.register(request);
    }

    /**
     * 본인 에이전트 목록.
     *
     * <p>{@code status}는 반복 가능하다 — {@code ?status=ACTIVE&status=PAYMENT_PENDING}.
     * 알 수 없는 값은 422다. 스프링 기본 enum 바인딩에 맡기면 400이 되므로 문자열로 받아 직접 푼다.
     */
    @GetMapping
    public CursorPage<AgentResponse> list(
            @RequestParam(name = "status", required = false) List<String> statuses,
            @RequestParam(name = "performanceId", required = false) Long performanceId,
            CursorPageRequest page) {

        return agentService.list(parseStatuses(statuses), performanceId, page);
    }

    @GetMapping("/{agentId}")
    public AgentResponse detail(@PathVariable Long agentId) {
        return agentService.detail(agentId);
    }

    @PatchMapping("/{agentId}")
    public AgentResponse update(@PathVariable Long agentId, @RequestBody UpdateAgentRequest request) {
        return registrationService.update(agentId, request);
    }

    @PostMapping("/{agentId}/extend")
    public AgentStateResponse extend(@PathVariable Long agentId, @RequestBody ExtendAgentRequest request) {
        return registrationService.extend(agentId, request);
    }

    /**
     * 취소. 본문이 없는 메서드라 {@code version}을 쿼리로 받는다(§1.4).
     *
     * <p>{@code required = false}로 받아 누락을 직접 판정하는 이유는 오류코드 때문이다 —
     * 스프링이 던지는 누락 예외는 400 {@code MALFORMED_REQUEST}로 매핑되는데
     * §1.12는 이 경우를 400 {@code VERSION_REQUIRED}로 규정한다.
     */
    @DeleteMapping("/{agentId}")
    public AgentStateResponse cancel(
            @PathVariable Long agentId,
            @RequestParam(name = "version", required = false) Integer version) {

        return agentService.cancel(agentId, version);
    }

    @PostMapping("/{agentId}/recreate")
    @ResponseStatus(HttpStatus.CREATED)
    @Idempotent(operation = "RECREATE_AUTOMATIC_PURCHASE", resourceType = "AGENT")
    public AgentResponse recreate(@PathVariable Long agentId, @RequestBody RecreateAgentRequest request) {
        return registrationService.recreate(agentId, request);
    }

    /**
     * 종결된 에이전트를 목록에서 숨긴다({@code AP-REG-011}). 본문이 없고 {@code version}도 받지 않는다 —
     * 숨김은 상태 전이가 아니라 소유자의 표시 값이라 {@code version}을 올리지 않는다.
     */
    @PostMapping("/{agentId}/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void hide(@PathVariable Long agentId) {
        agentService.hide(agentId);
    }

    /** 본인의 종결된 에이전트를 한 번에 숨긴다. 진행 중인 것은 남는다({@code AP-REG-011}). */
    @PostMapping("/hide-ended")
    public HiddenAgentsResponse hideEnded() {
        return new HiddenAgentsResponse(agentService.hideEnded());
    }

    private static List<AgentStatus> parseStatuses(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<AgentStatus> parsed = new ArrayList<>(raw.size());
        for (String value : raw) {
            try {
                parsed.add(AgentStatus.valueOf(value));
            } catch (IllegalArgumentException e) {
                throw ApiException.validation(List.of(new FieldErrorItem(
                        "status", "STATUS_INVALID", "알 수 없는 상태입니다.")));
            }
        }
        return parsed;
    }
}
