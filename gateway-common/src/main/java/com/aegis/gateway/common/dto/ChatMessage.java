package com.aegis.gateway.common.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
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
public class ChatMessage {
    private String role;
    private String content;
    private String name;

    /** DeepSeek R1 / 深度思考模型的思维链增量字段 */
    @JsonProperty("reasoning_content")
    private String reasoningContent;

    /** OpenAI 协议 Tool Calling / Function Calling 返回的工具调用列表 */
    @JsonProperty("tool_calls")
    private List<Map<String, Object>> toolCalls;

    /** role="tool" 消息对应的调用 ID */
    @JsonProperty("tool_call_id")
    private String toolCallId;
}
