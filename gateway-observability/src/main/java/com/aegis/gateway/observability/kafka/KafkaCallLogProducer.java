package com.aegis.gateway.observability.kafka;

import com.aegis.gateway.observability.event.LlmCallEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Kafka 异步事件生产者（仅在 aegis.gateway.observability.kafka-enabled=true 时启用）：
 * 将 LlmCallEvent 序列化投递至 Kafka Topic，实现网关转发与日志落库的彻底异步削峰解耦。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aegis.gateway.observability.kafka-enabled", havingValue = "true")
public class KafkaCallLogProducer {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Value("${aegis.gateway.observability.kafka-topic:aegis.llm.call.events}")
    private String topic;

    public void send(LlmCallEvent event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            String key = event.traceId() != null ? event.traceId() : String.valueOf(event.tenantId());
            kafkaTemplate.send(topic, key, payload).whenComplete((res, ex) -> {
                if (ex != null) {
                    log.warn("[traceId={}] Failed to publish LlmCallEvent to Kafka topic {}: {}",
                            event.traceId(), topic, ex.getMessage());
                }
            });
        } catch (Exception ex) {
            log.warn("Failed to serialize LlmCallEvent for Kafka: {}", ex.getMessage());
        }
    }
}
