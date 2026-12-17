# Executable stranger quickstart

This is a minimal Java 21 / Spring Boot 3.4.x consumer using only the DevScope starter and
Spring Boot's base starter. HTTP and transaction adapters remain optional.

## Install and dependencies

From a DevScope checkout:

```powershell
mvn -o clean install -DskipTests
```

Use these dependencies:

```xml
<dependency>
  <groupId>io.devscope</groupId><artifactId>devscope-spring-boot-starter</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter</artifactId>
</dependency>
```

The starter does not require `spring-boot-starter-web` or `spring-tx` for this non-web workflow.

```yaml
devscope:
  enabled: true
  mode: DEVELOPMENT
  service: { name: stranger-orders, environment: local }
  storage: { directory: ./stranger-data }
  privacy:
    allowlisted-attributes: [item_count, order_id, expected_items, previousState, newState]
```

## Invariant and workflow

Register an `InvariantRegistry` bean:

```java
import io.devscope.api.invariant.*;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.families.CounterReconciliationInvariant;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.Optional;
import java.util.Set;

@Configuration
class StrangerConfiguration {
@Bean
InvariantRegistry invariantRegistry() {
    var registry = new DefaultInvariantRegistry();
    registry.register(CounterReconciliationInvariant.builder()
        .id("order.item-count").version("1")
        .description("The stored item count equals the complete item population")
        .metadata(new InvariantMetadata("orders", Severity.ERROR,
            Set.of(EnvironmentScope.PRODUCTION_SAFE), ConsistencyModel.IMMEDIATE,
            Optional.empty()))
        .parentEntityType("order").storedCounterAttribute("item_count")
        .populationKeyAttribute("order_id").expectedChildCountAttribute("expected_items")
        .childEntityType("order_item").aggregation(CounterReconciliationInvariant.Aggregation.COUNT)
        .boundary(EvaluationBoundary.BUNDLE_WINDOW).build());
    return registry;
}
}
```

Inject `DevScopeClient` into a `CommandLineRunner` and use one synchronous scope:

```java
try (WorkflowScope scope = client.beginWorkflow("order.finalize")) {
    scope.stateChange().entityType("order").entityId("order-42")
        .operation("order.finalize").previousState("CREATED").newState("PAID")
        .attribute("item_count", storedCount).attribute("order_id", "order-42")
        .attribute("expected_items", 2L).record();
    scope.stateChange().entityType("order_item").entityId("item-1")
        .operation("order.item.observe").attribute("order_id", "order-42").record();
    if (!scenario.equals("incomplete")) {
        scope.stateChange().entityType("order_item").entityId("item-2")
            .operation("order.item.observe").attribute("order_id", "order-42").record();
    }
    scope.complete();
}
```

Run the same application three times:

```powershell
mvn spring-boot:run "-Dspring-boot.run.arguments=--scenario=valid"
mvn spring-boot:run "-Dspring-boot.run.arguments=--scenario=violation"
mvn spring-boot:run "-Dspring-boot.run.arguments=--scenario=incomplete"
```

Expected results are `SATISFIED` (stored 2 / observed 2), `VIOLATED` (stored 3 / observed 2),
and `INCONCLUSIVE / POPULATION_INCOMPLETE` (one observed child / expected 2). The violation report
includes all three supporting event references, stored-versus-observed values, operation/entity
localization and no root-cause claim. `expected_items=2` is supplied by the application; DevScope
does not independently establish the real business population.

## Evaluation lifecycle

`WorkflowScope.complete()` admits a bundle to the bounded collector. Persistence and automatic
evaluation happen asynchronously after persistence. Evaluation is best effort; queue rejection
and evaluator failures are reported to stderr. The current public API has no evaluator-completion
future. A non-web command-line process must therefore remain alive long enough to see the finding,
or use an application-owned lifecycle/executor arrangement. Immediate JVM exit does not guarantee
delivery. The workflow is synchronous and single-bundle.
