package com.villaguard.telegram;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Bot API 응답 공통 모양 {ok, result} 또는 {ok:false, error_code, description, parameters}.
 *
 * @param <T> result 타입
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record TelegramResponse<T>(@JsonProperty("ok") boolean ok, @JsonProperty("result") T result,
		@JsonProperty("error_code") Integer errorCode, @JsonProperty("description") String description,
		@JsonProperty("parameters") Parameters parameters) {

	/** @param retryAfter 429일 때 기다릴 초 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record Parameters(@JsonProperty("retry_after") Integer retryAfter) {
	}

}
