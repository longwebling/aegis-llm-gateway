package com.aegis.gateway.observability.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("llm_call_log")
public class LlmCallLogEntity {

    @Id
    private Long id;

    @Column("trace_id")
    private String traceId;

    @Column("tenant_id")
    private Long tenantId;

    @Column("logical_model")
    private String logicalModel;

    @Column("actual_channel_id")
    private Long actualChannelId;

    @Column("actual_channel_name")
    private String actualChannelName;

    @Column("event_stage")
    private String eventStage;

    @Column("error_code")
    private String errorCode;

    @Column("http_status")
    private Integer httpStatus;

    @Column("stream_mode")
    private Integer streamMode;

    @Column("ttft_ms")
    private Integer ttftMs;

    @Column("total_latency_ms")
    private Integer totalLatencyMs;

    @Column("prompt_tokens")
    private Integer promptTokens;

    @Column("completion_tokens")
    private Integer completionTokens;

    @Column("total_tokens")
    private Integer totalTokens;

    @Column("cost_amount")
    private BigDecimal costAmount;

    @Column("cache_hit")
    private Integer cacheHit;

    @Column("error_msg")
    private String errorMsg;

    @Column("created_at")
    private LocalDateTime createdAt;
}
