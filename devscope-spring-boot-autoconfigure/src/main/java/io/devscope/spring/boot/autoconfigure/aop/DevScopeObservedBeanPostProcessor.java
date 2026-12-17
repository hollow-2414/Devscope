package io.devscope.spring.boot.autoconfigure.aop;

import io.devscope.api.capture.DevScopeObserved;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScope;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import io.devscope.storage.bundle.LocalEvidenceStore;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opt-in {@link BeanPostProcessor} that wraps only beans carrying {@link DevScopeObserved}
 * on the class or a method. No broad package scanning is performed.
 *
 * <p>Synchronous boundary only; self-invocation on {@code this} bypasses Spring AOP proxies.</p>
 */
public final class DevScopeObservedBeanPostProcessor implements BeanPostProcessor, Ordered {

    private final ObjectProvider<DefaultDevScopeClient> clientProvider;
    private final ObjectProvider<DevScopeProperties> propertiesProvider;

    public DevScopeObservedBeanPostProcessor(
        ObjectProvider<DefaultDevScopeClient> clientProvider,
        ObjectProvider<DevScopeProperties> propertiesProvider
    ) {
        this.clientProvider = clientProvider;
        this.propertiesProvider = propertiesProvider;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (isDevScopeInfrastructure(bean)) {
            return bean;
        }
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        if (!hasObservedAnnotation(targetClass)) {
            return bean;
        }
        if (Modifier.isFinal(targetClass.getModifiers())) {
            return bean;
        }
        ProxyFactory factory = new ProxyFactory(bean);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new ObservedMethodInterceptor(targetClass));
        return factory.getProxy(bean.getClass().getClassLoader());
    }

    private static boolean isDevScopeInfrastructure(Object bean) {
        return bean instanceof DefaultDevScopeClient
            || bean instanceof DevScopeProperties
            || bean instanceof AsyncBatchingEvidenceCollector
            || bean instanceof LocalEvidenceStore
            // These integrations are optional. Keep their type names as strings so the
            // core AOP post-processor can load when web/transaction APIs are absent.
            || optionalInfrastructureType(bean, "io.devscope.spring.boot.autoconfigure.http.DevScopeHttpServerFilter")
            || optionalInfrastructureType(bean, "io.devscope.spring.boot.autoconfigure.tx.DevScopeTransactionExecutionListener")
            || bean instanceof DevScopeObservedBeanPostProcessor;
    }

    private static boolean optionalInfrastructureType(Object bean, String typeName) {
        return bean.getClass().getName().equals(typeName);
    }

    private static boolean hasObservedAnnotation(Class<?> targetClass) {
        if (AnnotatedElementUtils.hasAnnotation(targetClass, DevScopeObserved.class)) {
            return true;
        }
        AtomicBoolean found = new AtomicBoolean(false);
        ReflectionUtils.doWithMethods(targetClass, method -> {
            if (!found.get()
                && method.getDeclaringClass() != Object.class
                && AnnotatedElementUtils.hasAnnotation(method, DevScopeObserved.class)) {
                found.set(true);
            }
        });
        return found.get();
    }

    private final class ObservedMethodInterceptor implements MethodInterceptor {

        private final Class<?> targetClass;

        private ObservedMethodInterceptor(Class<?> targetClass) {
            this.targetClass = targetClass;
        }

        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            Method method = invocation.getMethod();
            DevScopeObserved annotation = AnnotatedElementUtils.findMergedAnnotation(method, DevScopeObserved.class);
            if (annotation == null) {
                Method specificMethod = AopUtils.getMostSpecificMethod(method, targetClass);
                annotation = AnnotatedElementUtils.findMergedAnnotation(specificMethod, DevScopeObserved.class);
            }
            if (annotation == null) {
                annotation = AnnotatedElementUtils.findMergedAnnotation(targetClass, DevScopeObserved.class);
            }
            if (annotation == null) {
                return invocation.proceed();
            }

            DefaultDevScopeClient client = clientProvider.getIfAvailable();
            DevScopeProperties properties = propertiesProvider.getIfAvailable();
            if (client == null || properties == null || !properties.isEnabled()) {
                return invocation.proceed();
            }

            String opName = !annotation.value().isBlank()
                ? annotation.value().trim()
                : targetClass.getSimpleName() + "." + method.getName();

            boolean pushed = false;
            try {
                ExecutionScope parent = ExecutionScopeHolder.currentScope().orElse(ExecutionScope.empty());
                String newSpanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                ExecutionScope child = new ExecutionScope(
                    parent.traceId(),
                    Optional.of(newSpanId),
                    parent.spanId(),
                    parent.correlationId(),
                    parent.causedByEventId()
                );
                ExecutionScopeHolder.pushScope(child);
                pushed = true;
            } catch (RuntimeException ex) {
                if (properties.isStrictTestMode()) {
                    throw ex;
                }
            }

            long startNanos = System.nanoTime();
            Outcome outcome = Outcome.SUCCESS;
            Throwable failure = null;
            try {
                return invocation.proceed();
            } catch (Throwable t) {
                outcome = Outcome.FAILURE;
                failure = t;
                throw t;
            } finally {
                long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                try {
                    Map<String, AttributeValue> attrs = new TreeMap<>();
                    attrs.put("operation.duration_ms", AttributeValue.ofInteger(durationMs));
                    if (failure != null) {
                        attrs.put("exception.type", AttributeValue.ofString(failure.getClass().getName()));
                    }
                    client.emitRawEvent(
                        EventType.SERVICE_OPERATION,
                        opName,
                        OperationKind.INTERNAL,
                        outcome,
                        null,
                        null,
                        attrs,
                        List.of(),
                        Set.of()
                    );
                } catch (RuntimeException ex) {
                    if (properties.isStrictTestMode()) {
                        if (failure == null) {
                            throw ex;
                        }
                        failure.addSuppressed(ex);
                    }
                } finally {
                    if (pushed) {
                        ExecutionScopeHolder.popScope();
                    }
                }
            }
        }
    }
}
