package com.aegis.gateway.core.cache;

/**
 * 文本向量化抽象接口：
 * 默认提供零外部依赖的本地轻量向量实现（LocalHashEmbeddingService），
 * 生产环境可无缝替换为 OpenAI / 通义千问 / BGE-M3 Embedding 服务。
 */
public interface EmbeddingService {

    float[] embed(String text);
}
