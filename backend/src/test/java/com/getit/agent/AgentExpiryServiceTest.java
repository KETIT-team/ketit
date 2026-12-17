package com.getit.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.getit.contract.NotificationService;
import com.getit.matching.MatchingRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 만료 알림이 여는 탭만 본다. 나머지 만료 흐름은 스케줄러·매칭 통합 테스트가 본다. */
class AgentExpiryServiceTest {

    @Test
    void 만료된_에이전트는_지난_자동구매_탭을_가리킨다() {
        AgentRepository agentRepository = mock(AgentRepository.class);
        MatchingRepository matchingRepository = mock(MatchingRepository.class);
        NotificationService notificationService = mock(NotificationService.class);
        Agent agent = mock(Agent.class);
        when(agent.getUserId()).thenReturn(9L);
        when(matchingRepository.expireAgent(eq(1L), any())).thenReturn(1);
        when(agentRepository.findById(1L)).thenReturn(Optional.of(agent));

        boolean expired = new AgentExpiryService(agentRepository, matchingRepository, notificationService)
                .expire(1L);

        assertThat(expired).isTrue();
        // 만료된 에이전트는 진행 중이 아니라 지난 자동구매 탭에 있다 — 알림이 그 탭으로 가야 한다.
        verify(notificationService).notify(
                eq(9L), eq("AUTO_PURCHASE_EXPIRED"), eq(1L), anyString(), anyString(), eq("/my/purchases?tab=agents&sub=ended"));
    }
}
