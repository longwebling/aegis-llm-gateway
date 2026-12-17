package com.aegis.gateway.observability.kafka;

import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.sink.CallLogBatchWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Kafka 异步审计日志消费者（仅在 aegis.gateway.observability.kafka-enabled=true 时启用）：
 * 消费 aegis.llm.call.events 主题消息并交由 CallLogBatchWriter 批量写入 MySQL llm_call_log 表。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aegis.gateway.observability.kafka-enabled", havingValue = "true")
public class KafkaCallLogConsumer {

    private final ObjectMapper objectMapper;
    private final ObjectProvider<CallLogBatchWriter> batchWriterProvider;

    @KafkaListener(
            topics = "${aegis.gateway.observability.kafka-topic:aegis.llm.call.events}",
            groupId = "${spring.kafka.consumer.group-id:aegis-observability-group}"
    )
    public void onMessage(String payload) {
        try {
            LlmCallEvent event = objectMapper.readValue(payload, LlmCallEvent.class);
            CallLogBatchWriter writer = batchWriterProvider.getIfAvailable();
            if (writer != null) {
                writer.enqueue(event);
            }
        } catch (Exception ex) {
            log.warn("Failed to deserialize Kafka LlmCallEvent message: {}", ex.getMessage());
        }
    }
}
