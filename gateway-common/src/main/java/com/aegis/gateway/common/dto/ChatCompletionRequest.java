package com.aegis.gateway.common.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatCompletionRequest {

    @NotBlank(message = "model must not be blank")
    private String model;

    @NotEmpty(message = "messages must not be empty")
    private List<@NotNull(message = "message must not be null") ChatMessage> messages;

    private Double temperature;

    @JsonProperty("top_p")
    private Double topP;

    @JsonProperty("max_tokens")
    private Integer maxTokens;

    private Boolean stream;

    @JsonProperty("stream_options")
    private Map<String, Object> streamOptions;

    /** OpenAI 协议工具定义列表（供 Spring AI / LangChain / Multi-Agent Tool Calling 透传） */
    private List<Map<String, Object>> tools;

    @JsonProperty("tool_choice")
    private Object toolChoice;

    private String user;

    @JsonIgnore
    public boolean isStreamEnabled() {
        return Boolean.TRUE.equals(stream);
    }

    public boolean hasTools() {
        return tools != null && !tools.isEmpty();
    }
}
