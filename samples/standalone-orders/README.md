# DevScope standalone orders sample

This is a small, local-only Java 21 Spring Boot application using the public
`devscope-spring-boot-starter` dependency. It records two order workflows, waits for
`PERSISTED`, discovers the resulting bundles through `EvidenceBundleCatalog`, requires an
explicit selection, and prints deterministic diagnostic reports.

For a fresh consumer project with complete copyable files and the minimal starter-plus-base
dependency set, see [`docs/stranger-quickstart.md`](../../docs/stranger-quickstart.md). This
sample includes optional web/transaction integration dependencies because it exercises the
broader Spring validation surface.

## Prerequisites

- Microsoft OpenJDK 21 (the repository verification uses `C:\Users\amank\.jdks\ms-21.0.12`).
- Maven 3.9 or newer.
- No database, broker, cloud account or paid service.

## Build and run

From the repository root, install the current DevScope snapshot artifacts into the local Maven
repository:

```powershell
$env:JAVA_HOME='C:\Users\amank\.jdks\ms-21.0.12'
mvn clean install -DskipTests
```

Build and run the sample:

```powershell
cd samples/standalone-orders
mvn clean package
mvn spring-boot:run -Dspring-boot.run.arguments="--devscope.sample.select-all"
```

The run prints three `ACCEPTED` receipt IDs, waits for each matching `PERSISTED` lifecycle signal,
then lists a bounded catalog page. Each catalog row contains its explicit selection index, bundle
ID, creation time, schema version, persisted completeness, event count and availability. The
`--devscope.sample.select-all` flag is an explicit request to investigate every listed bundle; the
sample never silently chooses the latest bundle.

The public state-change recording API does not provide a transaction that groups multiple state
changes into one bundle; collector batching is an internal asynchronous boundary. Therefore the
sample investigates `CREATED -> PAID` and `PAID -> SHIPPED` as two individually valid bundles.
Their `SATISFIED` results do not, by themselves, prove that one replayed bundle contains the
complete three-state history. The invalid `CREATED -> SHIPPED` workflow reports `VIOLATED`,
identifies `workflow.advance`, and does not claim a root cause.

During the normal capture workflow, to investigate one catalog row instead of all rows, use its
printed one-based index:

```powershell
mvn spring-boot:run -Dspring-boot.run.arguments="--devscope.sample.select-index=2"
```

Because `--devscope.sample.replay-id` is absent, this command records the three normal sample
transitions before listing the catalog and selecting row 2. It is not a capture-free restart
operation. You can also select an exact returned ID from that same run with
`--devscope.sample.bundle-id=<bundle-id>`. If no explicit selection flag is supplied, the sample
prints the catalog and fails with a clear selection message.

The lifecycle callback only completes an in-memory signal. Investigation runs on the sample's
application-owned executor, never synchronously on the collector or storage writer. Notifications
are bounded and best-effort, so applications should retain admission receipts and treat `ACCEPTED`
as queued—not persisted—until `PERSISTED` is observed.

## Replay after restart

For a pure replay after restart, retain a bundle ID printed by an earlier run and pass it through
the dedicated replay argument:

```powershell
mvn spring-boot:run -Dspring-boot.run.arguments="--devscope.sample.replay-id=<bundle-id>"
```

With `--devscope.sample.replay-id`, the application skips the new-transition capture block, opens
the same `./devscope-data` directory, lists the catalog, and investigates that exact retained ID.
The ID must come from an earlier execution; the sample does not provide a capture-free catalog-only
selection command. The restart path does not wait for or fabricate a lifecycle event. A `PERSISTED` row reflects the configured durability boundary; a
`RECOVERED_REPLAYABLE` row means valid evidence was recovered and can be replayed, but does not
prove that an unsealed pre-crash segment had reached its durability boundary. If catalog pagination
becomes stale because the index changes, the sample reports that condition and restarts the bounded
listing.

The replay argument is intentionally different from `--devscope.sample.select-index` and
`--devscope.sample.bundle-id`: those selection options are part of the normal capture workflow and
do not suppress new captures.

## Storage cleanup

The sample stores local evidence under `samples/standalone-orders/devscope-data`. Stop the sample
before cleanup, then remove that directory:

```powershell
Remove-Item -LiteralPath .\devscope-data -Recurse -Force
```

The sample is a validation fixture, not a published distribution or production-readiness claim.

## Automatic order-count validation

To run the product-validation vertical slice, use the synchronous workflow scope. It records one
order snapshot and two item observations as one evaluation unit; the intentionally stored count is
three while the observed population is two:

```powershell
mvn spring-boot:run -Dspring-boot.run.arguments="--devscope.sample.automatic"
```

The bounded automatic evaluator prints a deterministic `order.item-count` finding with
`VIOLATED / PREDICATE_VIOLATED`, supporting event references, operation/entity localization,
completeness, the application-declared population-boundary assumption, and root-cause abstention.
The workflow scope is synchronous only; asynchronous propagation is not supported by this sample.
