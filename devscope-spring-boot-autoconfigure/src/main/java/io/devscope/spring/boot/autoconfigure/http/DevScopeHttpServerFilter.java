package io.devscope.spring.boot.autoconfigure.http;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.core.id.IdentifierValidator;
import io.devscope.core.time.EvidenceClock;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScope;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Servlet filter capturing allowlisted {@code HTTP_SERVER} evidence without reading
 * request/response bodies, query strings, authorization headers, or cookies.
 */
public final class DevScopeHttpServerFilter extends OncePerRequestFilter {

    private static final String TRACEPARENT_HEADER = "traceparent";

    private final DefaultDevScopeClient client;
    private final DevScopeProperties properties;
    private final EvidenceClock clock;

    public DevScopeHttpServerFilter(
        DefaultDevScopeClient client,
        DevScopeProperties properties,
        EvidenceClock clock
    ) {
        this.client = client;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        Optional<W3cTraceParentParser.TraceContext> traceCtx =
            W3cTraceParentParser.parse(request.getHeader(TRACEPARENT_HEADER));

        Optional<String> correlationId = Optional.ofNullable(
            request.getHeader(properties.getCapture().getCorrelationHeader())
        ).filter(val -> IdentifierValidator.isValidSafeIdentifier(val, 128));

        ExecutionScope scope = new ExecutionScope(
            traceCtx.map(W3cTraceParentParser.TraceContext::traceId),
            traceCtx.map(ignored -> W3cTraceParentParser.newLocalSpanId()),
            traceCtx.map(W3cTraceParentParser.TraceContext::parentSpanId),
            correlationId,
            Optional.empty()
        );

        long startNanos = clock.monotonicTimeNanos();
        Throwable uncaught = null;
        ExecutionScopeHolder.pushScope(scope);
        try {
            filterChain.doFilter(request, response);
        } catch (Throwable ex) {
            uncaught = ex;
            throw ex;
        } finally {
            try {
                long durationNanos = Math.max(0L, clock.monotonicTimeNanos() - startNanos);
                int status = response.getStatus();
                Outcome outcome = (uncaught == null && status < 500) ? Outcome.SUCCESS : Outcome.FAILURE;

                String route = resolveSafeRoute(request);
                String method = request.getMethod() != null ? request.getMethod() : "UNKNOWN";

                Map<String, AttributeValue> attrs = new TreeMap<>();
                attrs.put("http.request.method", AttributeValue.ofEnum(method));
                attrs.put("http.route", AttributeValue.ofString(route));
                attrs.put("http.response.status_code", AttributeValue.ofInteger(status));
                attrs.put("duration.nanos", AttributeValue.ofInteger(durationNanos));
                if (uncaught != null) {
                    attrs.put("exception.type", AttributeValue.ofString(uncaught.getClass().getName()));
                }

                client.emitRawEvent(
                    EventType.HTTP_SERVER,
                    method + " " + route,
                    OperationKind.SERVER,
                    outcome,
                    null,
                    null,
                    attrs,
                    List.of(),
                    Set.of()
                );
            } catch (RuntimeException ignored) {
                if (properties.isStrictTestMode()) {
                    throw ignored;
                }
            } finally {
                ExecutionScopeHolder.popScope();
            }
        }
    }

    private static String resolveSafeRoute(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern instanceof String route && !route.isBlank()) {
            return route;
        }
        String uri = request.getRequestURI();
        return (uri == null || uri.isBlank()) ? "/" : uri;
    }
}
