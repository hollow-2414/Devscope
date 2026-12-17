package io.devscope.spring.boot.autoconfigure.config;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches only when {@code devscope.enabled=true} and {@code devscope.mode} is not {@code DISABLED}.
 */
public final class DevScopeEnabledCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        boolean enabled = Boolean.parseBoolean(context.getEnvironment().getProperty("devscope.enabled", "false"));
        String mode = context.getEnvironment().getProperty("devscope.mode", "DEVELOPMENT");
        if (!enabled) {
            return ConditionOutcome.noMatch("devscope.enabled is not true");
        }
        if ("DISABLED".equalsIgnoreCase(mode)) {
            return ConditionOutcome.noMatch("devscope.mode is DISABLED");
        }
        return ConditionOutcome.match("devscope.enabled=true and mode=" + mode);
    }
}
