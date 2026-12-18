package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 큐 선언(설계 §4.2)과 DB 일꾼 조건(설계 §7)을 고정한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class NotificationRabbitConfigTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired AmqpAdmin amqpAdmin;
    @Autowired org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate;

    @Test
    void publishesOnSeparateConnection() {
        // 브로커가 발행 연결을 막아도(메모리·디스크 경보) 소비자 ACK가 같은 연결에 묶여 멈추지 않게 한다.
        assertThat(rabbitTemplate.isUsePublisherConnection()).isTrue();
    }

    private JsonNode queueInfo(String name) throws Exception {
        // 선언은 RabbitAdmin이 첫 연결 때 한다. 큐 정보를 한 번 읽어 연결을 연다.
        amqpAdmin.getQueueInfo(name);
        String auth = Base64.getEncoder().encodeToString("guest:guest".getBytes());
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        TestcontainersConfiguration.rabbitManagementUrl() + "/api/queues/%2F/" + name))
                .header("Authorization", "Basic " + auth).build();
        HttpResponse<String> response =
                HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(name).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    @Test
    void declaresQuorumQueuesWithDlq() throws Exception {
        for (String name : new String[] {NotificationRabbitConfig.PUSH_QUEUE,
                NotificationRabbitConfig.SMS_QUEUE}) {
            JsonNode info = queueInfo(name);
            assertThat(info.path("durable").asBoolean()).as(name).isTrue();
            JsonNode args = info.path("arguments");
            assertThat(args.path("x-queue-type").asText()).isEqualTo("quorum");
            assertThat(args.path("x-overflow").asText()).isEqualTo("reject-publish");
            assertThat(args.path("x-delivery-limit").asInt()).isEqualTo(3);
            assertThat(args.path("x-dead-letter-exchange").asText()).isEqualTo("notify.dlx");
            assertThat(args.path("x-dead-letter-strategy").asText()).isEqualTo("at-least-once");
        }
        JsonNode dlq = queueInfo(NotificationRabbitConfig.DLQ);
        assertThat(dlq.path("arguments").path("x-queue-type").asText()).isEqualTo("quorum");

        String auth = Base64.getEncoder().encodeToString("guest:guest".getBytes());
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        TestcontainersConfiguration.rabbitManagementUrl()
                                + "/api/bindings/%2F/e/notify.dlx/q/notify.dlq"))
                .header("Authorization", "Basic " + auth).build();
        JsonNode bindings = JSON.readTree(HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofString()).body());
        assertThat(bindings.findValuesAsString("routing_key"))
                .containsExactlyInAnyOrder("notify.push", "notify.sms");
    }

    @Test
    void dbWorkerOnlyWhenTransportDb() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(WorkerDeps.class, NotificationDeliveryWorker.class);

        runner.withPropertyValues("getit.notification.transport=db", "getit.scheduling.enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(NotificationDeliveryWorker.class));
        runner.withPropertyValues("getit.notification.transport=rabbit", "getit.scheduling.enabled=true")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(NotificationDeliveryWorker.class));
        runner.withPropertyValues("getit.notification.transport=db", "getit.scheduling.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(NotificationDeliveryWorker.class));
        runner.withPropertyValues("getit.notification.transport=rabbit", "getit.scheduling.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(NotificationDeliveryWorker.class));
    }

    static class WorkerDeps {
        @Bean NotificationDeliveryRepository deliveries() {
            return org.mockito.Mockito.mock(NotificationDeliveryRepository.class);
        }
        @Bean NotificationDeliveryService deliveryService() {
            return org.mockito.Mockito.mock(NotificationDeliveryService.class);
        }
    }
}
