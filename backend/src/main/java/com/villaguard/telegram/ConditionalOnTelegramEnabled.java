package com.villaguard.telegram;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.Conditional;

/**
 * 텔레그램이 켜져 있을 때(app.telegram.bot-token과 bot-username이 모두 있을 때)만 빈을 만든다.
 * polling·발송 작업자·Bot API 클라이언트에 붙인다. 꺼져 있으면 앱은 텔레그램 없이 정상 기동한다.
 */
@Target({ ElementType.TYPE, ElementType.METHOD })
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Conditional(TelegramEnabledCondition.class)
public @interface ConditionalOnTelegramEnabled {

}
