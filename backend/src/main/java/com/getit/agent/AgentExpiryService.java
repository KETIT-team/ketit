package com.getit.agent;

import com.getit.contract.NotificationService;
import com.getit.matching.MatchingRepository;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 에이전트 만료 한 건의 트랜잭션. 정본은 SEQ-11과 {@code AP-REC-003}이다.
 *
 * <p>스케줄러와 <b>다른 빈</b>인 것이 요점이다. 같은 빈 안에서 자기 메서드를 부르면 프록시를
 * 거치지 않아 {@code @Transactional}이 조용히 무시되고, 상태 갱신과 알림 저장이 서로 다른
 * 트랜잭션으로 흩어진다.
 */
@Service
public class AgentExpiryService {

    private final AgentRepository agentRepository;
    private final MatchingRepository matchingRepository;
    private final NotificationService notificationService;

    public AgentExpiryService(
            AgentRepository agentRepository,
            MatchingRepository matchingRepository,
            NotificationService notificationService) {

        this.agentRepository = agentRepository;
        this.matchingRepository = matchingRepository;
        this.notificationService = notificationService;
    }

    /**
     * 한 건을 만료한다. 실패해도 다른 건과 함께 롤백되지 않도록 트랜잭션을 따로 연다.
     *
     * <p>알림은 <b>영향 행이 1일 때만</b> 보낸다. 0행이면 그 에이전트는 만료된 것이 아니라
     * 매칭에 선점됐거나 사용자가 방금 연장한 것이다. 선점된 것은 곧 체결 또는 실패 알림을 따로
     * 받으므로, 여기서 만료 알림까지 보내면 사용자에게 모순된 두 알림이 간다.
     *
     * @return 실제로 만료됐으면 {@code true}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean expire(Long agentId) {
        if (matchingRepository.expireAgent(agentId, Instant.now()) == 0) {
            return false;
        }
        agentRepository.findById(agentId).ifPresent(agent -> notificationService.notify(
                agent.getUserId(), "AUTO_PURCHASE_EXPIRED", agentId,
                "자동구매가 만료되었습니다",
                "설정한 시간 안에 조건에 맞는 매물을 찾지 못했습니다. 같은 조건으로 다시 등록할 수 있습니다.",
                // 만료된 에이전트는 지난 자동구매 탭에 있다. 기본 경로로 보내면 진행 중 탭이
                // 열려 알림이 가리키는 항목이 화면에 없다.
                "/my/purchases?tab=agents&sub=ended"));
        return true;
    }
}
