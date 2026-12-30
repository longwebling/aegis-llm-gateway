package com.aegis.gateway.common.dto;

import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class EmbeddingResponse {

    private String object;
    private List<EmbeddingData> data;
    private String model;
    private Usage usage;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class EmbeddingData {
        private String object;
        private Integer index;
        @JsonIgnore
        private List<Double> embedding;
        @JsonIgnore
        private String base64Embedding;

        /** 保留原有数值列表接口，协议层原样传递上游选择的表示。 */
        @JsonGetter("embedding")
        public Object wireEmbedding() {
            return base64Embedding != null ? base64Embedding : embedding;
        }

        @JsonSetter("embedding")
        public void readEmbedding(JsonNode value) {
            if (value.isTextual()) {
                base64Embedding = value.textValue();
                embedding = null;
                return;
            }
            if (!value.isArray()) {
                throw new IllegalArgumentException("Expected an embedding array or base64 string");
            }
            List<Double> numbers = new ArrayList<>(value.size());
            for (JsonNode item : value) {
                if (!item.isNumber()) {
                    throw new IllegalArgumentException("Expected a numeric embedding element");
                }
                numbers.add(item.doubleValue());
            }
            embedding = numbers;
            base64Embedding = null;
        }
    }
}
