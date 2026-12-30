-- Aegis LLM Gateway Core Schema (MySQL 8.0+)
CREATE DATABASE IF NOT EXISTS aegis_gateway
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

USE aegis_gateway;

-- 1. 租户表
CREATE TABLE IF NOT EXISTS tenant (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    name            VARCHAR(64)    NOT NULL COMMENT '租户名称',
    status          TINYINT        NOT NULL DEFAULT 1 COMMENT '1-启用 0-禁用',
    rpm_limit       INT            NOT NULL DEFAULT 60 COMMENT '每分钟请求数上限',
    tpm_limit       BIGINT         NOT NULL DEFAULT 100000 COMMENT '每分钟 Token 上限',
    monthly_budget  DECIMAL(12, 4) NOT NULL DEFAULT 100.0000 COMMENT '月度预算上限(元/美元)',
    created_at      DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_tenant_name (name)
) ENGINE = InnoDB COMMENT ='租户配额表';

-- 2. 平台 API Key 凭证表
CREATE TABLE IF NOT EXISTS api_key (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id       BIGINT       NOT NULL COMMENT '所属租户 ID',
    key_hash        CHAR(64)     NOT NULL COMMENT 'SHA-256 哈希后的平台 Key',
    key_prefix      VARCHAR(20)  NOT NULL COMMENT 'Key 前缀展示(如 sk-aegis-xxxx)',
    allowed_models  JSON                  COMMENT '允许访问的逻辑模型别名列表',
    expire_at       DATETIME              COMMENT '过期时间，NULL 表示永不过期',
    status          TINYINT      NOT NULL DEFAULT 1 COMMENT '1-有效 0-吊销',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_key_hash (key_hash),
    KEY idx_tenant_id (tenant_id)
) ENGINE = InnoDB COMMENT ='平台凭证表';

-- 3. 上游模型通道表
CREATE TABLE IF NOT EXISTS model_channel (
    id                  BIGINT PRIMARY KEY AUTO_INCREMENT,
    channel_name        VARCHAR(64)    NOT NULL COMMENT '通道标识名',
    provider_type       VARCHAR(32)    NOT NULL COMMENT '厂商类型: openai/deepseek/qwen/mock',
    base_url            VARCHAR(255)   NOT NULL COMMENT '上游基础 URL',
    encrypted_api_key   VARCHAR(512)   NOT NULL COMMENT '加密存储的上游真实 API Key',
    actual_model        VARCHAR(128)   NOT NULL COMMENT '上游真实模型名',
    weight              INT            NOT NULL DEFAULT 100 COMMENT '权重(权重路由使用)',
    input_price_per_1k  DECIMAL(10, 6) NOT NULL DEFAULT 0.000000 COMMENT '输入每千 Token 单价',
    output_price_per_1k DECIMAL(10, 6) NOT NULL DEFAULT 0.000000 COMMENT '输出每千 Token 单价',
    timeout_ms          INT            NOT NULL DEFAULT 30000 COMMENT '首字/请求超时(ms)',
    status              TINYINT        NOT NULL DEFAULT 1 COMMENT '1-启用 0-禁用',
    created_at          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_channel_name (channel_name)
) ENGINE = InnoDB COMMENT ='上游模型通道表';

-- 4. 动态路由策略表
CREATE TABLE IF NOT EXISTS route_rule (
    id                   BIGINT PRIMARY KEY AUTO_INCREMENT,
    logical_model        VARCHAR(64) NOT NULL COMMENT '对外暴露的逻辑模型别名(如 fast-chat / reasoning-pro)',
    strategy             VARCHAR(32) NOT NULL DEFAULT 'WEIGHT' COMMENT '路由算法: WEIGHT / COST / LATENCY',
    primary_channel_ids  JSON        NOT NULL COMMENT '主模型通道 ID 列表',
    fallback_channel_ids JSON                 COMMENT '备用降级通道 ID 列表',
    timeout_ms           INT         NOT NULL DEFAULT 15000 COMMENT '首字超时阈值(ms)',
    enable_cache         TINYINT     NOT NULL DEFAULT 1 COMMENT '是否允许走语义缓存',
    status               TINYINT     NOT NULL DEFAULT 1 COMMENT '1-启用 0-禁用',
    created_at           DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_logical_model (logical_model)
) ENGINE = InnoDB COMMENT ='动态路由策略表';

-- 5. 异步调用审计与计费明细表
CREATE TABLE IF NOT EXISTS llm_call_log (
    id                BIGINT PRIMARY KEY AUTO_INCREMENT,
    trace_id          VARCHAR(64)    NOT NULL COMMENT '全链路追踪 ID',
    tenant_id         BIGINT         NOT NULL COMMENT '租户 ID',
    logical_model     VARCHAR(64)    NOT NULL COMMENT '请求的逻辑模型名',
    actual_channel_id BIGINT                  COMMENT '实际命中的上游通道 ID',
    actual_channel_name VARCHAR(255)          COMMENT '调用时的通道名，含仅在 YAML 中定义的通道',
    event_stage       VARCHAR(32)             COMMENT '调用结束时的网关阶段',
    error_code        VARCHAR(128)            COMMENT '原始网关错误码',
    http_status       INT            NOT NULL COMMENT 'HTTP 状态码',
    stream_mode       TINYINT        NOT NULL DEFAULT 0 COMMENT '1-流式 0-非流式',
    ttft_ms           INT                     COMMENT '首字延迟(ms)',
    total_latency_ms  INT            NOT NULL COMMENT '总耗时(ms)',
    prompt_tokens     INT            NOT NULL DEFAULT 0,
    completion_tokens INT            NOT NULL DEFAULT 0,
    total_tokens      INT            NOT NULL DEFAULT 0,
    cost_amount       DECIMAL(12, 6) NOT NULL DEFAULT 0.000000 COMMENT '本次调用费用',
    cache_hit         TINYINT        NOT NULL DEFAULT 0 COMMENT '1-命中语义缓存 0-未命中',
    error_msg         VARCHAR(512)            COMMENT '异常摘要',
    created_at        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_trace_id (trace_id),
    KEY idx_tenant_created (tenant_id, created_at),
    KEY idx_model_created (logical_model, created_at)
) ENGINE = InnoDB COMMENT ='大模型调用明细与计费日志表';

-- 初始联调用种子数据（默认租户 + 开发 API Key + Mock 通道）
INSERT IGNORE INTO tenant (id, name, rpm_limit, tpm_limit, monthly_budget)
VALUES (1, 'default-dev-tenant', 600, 1000000, 1000.0000);

INSERT IGNORE INTO api_key (id, tenant_id, key_hash, key_prefix, allowed_models, status)
VALUES (1, 1, SHA2('sk-aegis-dev-123456', 256), 'sk-aegis-dev-123', JSON_ARRAY('*'), 1);

INSERT IGNORE INTO model_channel (id, channel_name, provider_type, base_url, encrypted_api_key, actual_model, weight)
VALUES (1, 'local-mock-primary', 'mock', 'http://localhost:8089/v1', 'mock-key', 'mock-gpt-4o-mini', 100);

INSERT IGNORE INTO route_rule (id, logical_model, strategy, primary_channel_ids, fallback_channel_ids, enable_cache)
VALUES (1, 'mock-chat', 'WEIGHT', JSON_ARRAY(1), JSON_ARRAY(), 1);
