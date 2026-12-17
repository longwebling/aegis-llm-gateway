package com.aegis.gateway.common.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class EmbeddingRequest {

    @NotBlank(message = "model must not be blank")
    private String model;

    /** OpenAI 规范兼容单条 String 或多条 List<String> */
    @NotNull(message = "input must not be null")
    private Object input;

    @JsonProperty("encoding_format")
    private String encodingFormat;

    private Integer dimensions;

    private String user;
}
