package com.aegis.gateway.admin.entity;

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
@Table("model_channel")
public class ModelChannelEntity {

    @Id
    private Long id;

    @Column("channel_name")
    private String channelName;

    @Column("provider_type")
    private String providerType;

    @Column("base_url")
    private String baseUrl;

    @Column("encrypted_api_key")
    private String encryptedApiKey;

    @Column("actual_model")
    private String actualModel;

    @Column("weight")
    private Integer weight;

    @Column("input_price_per_1k")
    private BigDecimal inputPricePer1k;

    @Column("output_price_per_1k")
    private BigDecimal outputPricePer1k;

    @Column("timeout_ms")
    private Integer timeoutMs;

    @Column("status")
    private Integer status;

    @Column("created_at")
    private LocalDateTime createdAt;

    @Column("updated_at")
    private LocalDateTime updatedAt;
}
