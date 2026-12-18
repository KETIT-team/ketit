package com.getit.agent;

import com.getit.agent.dto.AgentResponse;
import com.getit.agent.dto.AgentStateResponse;
import com.getit.agent.dto.CreateAgentRequest;
import com.getit.agent.dto.ExtendAgentRequest;
import com.getit.agent.dto.RecreateAgentRequest;
import com.getit.agent.dto.UpdateAgentRequest;
import org.springframework.stereotype.Service;

/**
 * 등록·재생성의 <b>트랜잭션 밖</b> 절차. 정본은 SEQ-01이다.
 *
 * <p>순서가 이 클래스의 전부다.
 * <ol>
 *   <li>에이전트를 커밋한다({@link AgentService} — 여기까지가 트랜잭션).</li>
 *   <li>커밋 이후 즉시 탐색을 건다({@link AgentActivationTrigger}). 여기서 체결이 일어나면
 *       카드 승인까지 진행되고 에이전트 상태가 바뀐다.</li>
 *   <li>바뀐 상태를 <b>다시 읽어</b> 응답을 만든다.</li>
 * </ol>
 *
 * <p><b>왜 별도 빈인가.</b> 1번이 커밋된 뒤에 2번이 일어나야 하고, 3번은 2번의 결과를 봐야 한다.
 * 같은 빈 안에서 자기 {@code @Transactional} 메서드를 부르면 프록시를 거치지 않아 경계가
 * 사라지므로, 트랜잭션 경계를 빈 경계로 만들어 순서를 코드 모양으로 강제한다.
 *
 * <p>이전에는 {@code TransactionSynchronization.afterCommit}으로 트리거를 걸었는데, 그러면
 * 응답 DTO가 트리거보다 <b>먼저</b> 만들어져 체결됐는데도 {@code ACTIVE}를 돌려줬다. §3의
 * 응답 표(체결 시 {@code DONE}·{@code PAYMENT_FAILED}·{@code PAYMENT_PENDING})가 성립하지
 * 않던 원인이다.
 *
 * <p>수정·연장도 같은 길을 탄다. 둘은 2026-11까지 {@code afterCommit}에 남아 있었는데,
 * {@code afterCommit}은 바깥 트랜잭션의 커넥션을 반납하기 <b>전에</b> 불린다. 그 위에서 매칭이
 * {@code REQUIRES_NEW}로 커넥션을 하나 더 잡고 토스 승인(최대 13초)까지 기다렸다. 동시 수정이
 * 풀 크기만큼 오면 요청마다 커넥션 하나를 쥔 채 두 번째를 기다려 풀 전체가 교착됐다.
 */
@Service
public class AgentRegistrationService {

    private final AgentService agentService;
    private final AgentActivationTrigger activationTrigger;

    public AgentRegistrationService(AgentService agentService, AgentActivationTrigger activationTrigger) {
        this.agentService = agentService;
        this.activationTrigger = activationTrigger;
    }

    public AgentResponse register(CreateAgentRequest request) {
        Long agentId = agentService.register(request);
        activationTrigger.activate(agentId);
        return agentService.createdResponse(agentId);
    }

    public AgentResponse recreate(Long sourceAgentId, RecreateAgentRequest request) {
        Long agentId = agentService.recreate(sourceAgentId, request);
        activationTrigger.activate(agentId);
        return agentService.createdResponse(agentId);
    }

    public AgentResponse update(Long agentId, UpdateAgentRequest request) {
        agentService.update(agentId, request);
        activationTrigger.activate(agentId);
        return agentService.createdResponse(agentId);
    }

    public AgentStateResponse extend(Long agentId, ExtendAgentRequest request) {
        agentService.extend(agentId, request);
        activationTrigger.activate(agentId);
        return agentService.extendedResponse(agentId);
    }
}
