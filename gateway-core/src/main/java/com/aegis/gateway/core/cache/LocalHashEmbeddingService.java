package com.aegis.gateway.core.cache;

import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 轻量级本地字符 N-gram 哈希向量化（Feature Hashing + L2 归一化）：
 * 同时兼容中英文提问，在离线/压测/无外部 Embedding Key 时即可稳定计算余弦相似度。
 */
@Component
public class LocalHashEmbeddingService implements EmbeddingService {

    private static final int DIMENSIONS = 256;

    @Override
    public float[] embed(String text) {
        float[] vector = new float[DIMENSIONS];
        if (text == null || text.isBlank()) {
            return vector;
        }

        // 归一化：去空白与常见标点、转小写
        String normalized = text.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{P}\\p{S}]+", "");
        if (normalized.isEmpty()) {
            return vector;
        }

        // 1-gram + 2-gram + 3-gram 组合特征，兼顾短句中文和英文相似问法
        addNgrams(vector, normalized, 1, 1.0f);
        addNgrams(vector, normalized, 2, 1.5f);
        addNgrams(vector, normalized, 3, 2.0f);

        // L2 归一化，后续余弦相似度等价于点积
        double normSq = 0.0;
        for (float v : vector) {
            normSq += (double) v * v;
        }
        float norm = (float) Math.sqrt(normSq);
        if (norm > 0f) {
            for (int i = 0; i < DIMENSIONS; i++) {
                vector[i] /= norm;
            }
        }
        return vector;
    }

    private void addNgrams(float[] vector, String text, int n, float weight) {
        if (text.length() < n) {
            return;
        }
        for (int i = 0; i <= text.length() - n; i++) {
            String gram = text.substring(i, i + n);
            int hash = gram.hashCode();
            int bucket = Math.floorMod(hash, DIMENSIONS);
            // 使用符号哈希减少碰撞偏差
            float sign = ((hash >>> 16) & 1) == 0 ? 1.0f : -1.0f;
            vector[bucket] += sign * weight;
        }
    }
}
