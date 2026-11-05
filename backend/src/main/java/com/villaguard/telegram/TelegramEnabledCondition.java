package com.villaguard.telegram;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * {@link ConditionalOnTelegramEnabled}의 판단. TelegramProperties.enabled()와 같은 기준
 * (토큰과 봇 이름이 모두 비어 있지 않음). 환경 변수 기본값이 빈 문자열(${TELEGRAM_BOT_TOKEN:})이라 빈 값도 꺼짐으로 본다.
 */
class TelegramEnabledCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		Environment env = context.getEnvironment();
		return StringUtils.hasText(env.getProperty("app.telegram.bot-token"))
				&& StringUtils.hasText(env.getProperty("app.telegram.bot-username"));
	}

}
