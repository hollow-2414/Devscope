# LocalMetadataIndex memory investigation

## Result

`LocalMetadataIndex` is a material memory consumer for high-cardinality metadata. In the controlled 100,000-entry run, the populated index plus its published snapshot retained approximately:

| Dataset shape | Before `publishSnapshot()` | After `publishSnapshot()` | Approx. published bytes/event |
|---|---:|---:|---:|
| Minimal identifiers | 38.6 MB | 49.4 MB | 494 B |
| Duplicate identifiers | 30.9 MB | 34.9 MB | 349 B |
| Full unique identifiers | 117.2 MB | 163.2 MB | 1,632 B |

These are retained-heap deltas from an empty warmed index, measured in separate JVM forks. They are not allocation-rate measurements and are not object-size estimates for a production workload. The full unique shape is the stress case: every event has distinct bundle, trace, transaction, correlation, and entity identifiers, so every secondary map has 100,000 key buckets.

The evidence supports treating the index as a significant memory bottleneck for high-cardinality workloads. It does not by itself select a redesign: production identifier cardinalities, query mix, retention window, and acceptable snapshot consistency still need to be specified.

## Structures retaining memory

`LocalMetadataIndex` maintains mutable writer-side structures:

- `byEventId`: one map entry per event, retaining the `EventIndexEntry`.
- `orderedEntries`: one reference per event, preserving append order.
- `byBundleId`, `byTraceId`, `byTransactionId`, `byCorrelationId`, and `byEntityId`: maps from identifier keys to mutable `ArrayList<EventIndexEntry>` buckets. Each unique key adds a map key, hash-table node, key object, bucket list, and entry reference; repeated keys share one bucket and are much cheaper.
- `bundleMetas`: one `BundleLocation` per bundle metadata record.
- `EventIndexEntry`: one record object per event, with an `Instant`, enum/service references, primitive locations, strings, and up to five `Optional` references.

`publishSnapshot()` creates a second graph:

- a copied ordered list;
- `Map.copyOf(byEventId)` and `Map.copyOf(bundleMetas)` maps;
- a copied map and copied list for each secondary index (`freezeListMap`);
- unmodifiable list wrappers around each copied secondary bucket.

The old mutable graph remains reachable from the `LocalMetadataIndex` instance while the new `IndexSnapshot` is published. The volatile snapshot keeps the latest immutable graph reachable for readers. During publication, peak live memory can therefore exceed the post-publication steady state.

## Environment and method

- Native Microsoft OpenJDK `21.0.12`.
- JVM flags for every fork: `-Xms512m -Xmx512m -XX:+UseSerialGC -XX:+UseCompressedOops`.
- Each measurement is a fresh JVM process, so class loading and prior datasets do not carry across repetitions.
- Dataset sizes: 10,000, 25,000, 50,000, and 100,000 events.
- Five repetitions per size and shape.
- Shapes:
  - `minimal`: unique event and bundle identifiers, no optional trace/transaction/correlation/entity identifiers.
  - `duplicate`: unique event identifiers but one shared value for bundle, trace, transaction, correlation, and entity identifiers.
  - `full`: unique values for all five secondary identifiers.
- The harness warms the class graph, measures an empty index, indexes all entries, measures before publication, calls `publishSnapshot()`, and measures after publication.
- Each heap measurement performs up to six `System.gc()` rounds and waits 100 ms between rounds, stopping early only after a small consecutive change. This reduces noise but does not make `System.gc()` a correctness guarantee.
- Retained heap is approximated as `Runtime.totalMemory() - Runtime.freeMemory()` after the GC rounds, minus the empty-index reading. Allocation rate is not measured.

Harness: [LocalMetadataIndexMemoryBench.java](/C:/Users/amank/Desktop/developer_project/scratch/bench/LocalMetadataIndexMemoryBench.java)

Runner: [run-index-memory-bench.ps1](/C:/Users/amank/Desktop/developer_project/scratch/bench/run-index-memory-bench.ps1)

## Summary measurements

Values below are medians of five repetitions. The raw values for every repetition are in the CSV artifacts.

| Shape | Entries | Median pre-publication delta | Median published delta | Pre B/event | Published B/event |
|---|---:|---:|---:|---:|---:|
| Minimal | 10,000 | 3.86 MB | 4.94 MB | 385.850 | 494.044 |
| Minimal | 25,000 | 9.72 MB | 12.43 MB | 388.936 | 497.016 |
| Minimal | 50,000 | 19.41 MB | 24.81 MB | 388.115 | 496.156 |
| Minimal | 100,000 | 38.60 MB | 49.40 MB | 385.967 | 493.987 |
| Duplicate | 10,000 | 3.20 MB | 3.60 MB | 319.686 | 359.893 |
| Duplicate | 25,000 | 7.90 MB | 8.90 MB | 315.856 | 355.939 |
| Duplicate | 50,000 | 15.91 MB | 17.91 MB | 318.141 | 358.183 |
| Duplicate | 100,000 | 30.89 MB | 34.89 MB | 308.850 | 348.871 |
| Full | 10,000 | 11.56 MB | 16.16 MB | 1,155.616 | 1,615.805 |
| Full | 25,000 | 29.37 MB | 40.87 MB | 1,174.642 | 1,634.720 |
| Full | 50,000 | 58.70 MB | 81.70 MB | 1,173.940 | 1,633.982 |
| Full | 100,000 | 117.18 MB | 163.19 MB | 1,171.848 | 1,631.871 |

The snapshot-only increment (`published delta - pre-publication delta`) is approximately 108 B/event for minimal data, 40 B/event for duplicate identifiers, and 460 B/event for full unique identifiers. The full case is expensive because snapshot publication copies five large secondary maps and their bucket lists in addition to the ordered and primary maps.

Raw measurements:

- [index-memory-results.csv](/C:/Users/amank/Desktop/developer_project/scratch/bench/index-memory-results.csv): 20 repetitions each for the initial minimal and full shapes, plus an initial bundle-only duplicate shape. The corrected duplicate results supersede that initial duplicate subset.
- [index-memory-duplicate-corrected.csv](/C:/Users/amank/Desktop/developer_project/scratch/bench/index-memory-duplicate-corrected.csv): 20 corrected duplicate-identifier repetitions.
- [index-memory-raw.log](/C:/Users/amank/Desktop/developer_project/scratch/bench/index-memory-raw.log): console output from the broad run.

## Heap histogram and dump evidence

The retained 100k full-shape process was kept alive while `jcmd` inspected it. The histogram reports:

| Class | Instances | Shallow bytes |
|---|---:|---:|
| `io.devscope.storage.index.EventIndexEntry` | 100,000 | 7,200,000 |
| `java.util.ArrayList` | 1,000,017 | 24,000,408 |
| `java.util.Collections$UnmodifiableRandomAccessList` | 500,001 | 12,000,024 |
| `java.util.LinkedHashMap$Entry` | 100,025 | 4,001,000 |
| `java.util.HashMap$Node` | 502,751 | 16,088,032 |
| `java.util.Optional` | 500,003 | 8,000,048 |
| `java.time.Instant` | 100,003 | 2,400,072 |
| `java.lang.String` | 606,121 | 14,546,904 |
| `byte[]` | 606,219 | 18,666,896 |
| `Object[]` | 1,001,300 | 50,531,128 |

The 100k heap dump is [heapdump-full-100k.hprof](/C:/Users/amank/Desktop/developer_project/scratch/bench/heapdump-full-100k.hprof), and the class histogram is [heap-histogram-full-100k.txt](/C:/Users/amank/Desktop/developer_project/scratch/bench/heap-histogram-full-100k.txt). The dump is suitable for MAT or another dominator-tree viewer. A dominator-tree tool was not installed in the execution environment, so no tool-generated retained-size-by-class dominator table is claimed here. The histogram is shallow size and should not be confused with the retained deltas above.

## Scaling and bottleneck findings

The measurements are monotonic at the tested sizes within each shape. Small deviations in bytes/event are consistent with hash-table capacity thresholds and the fixed cost of maps and bucket arrays. Repetitions were highly stable after warm-up; the larger variation in the first broad run came from the initial duplicate shape mistake, not runtime noise.

Confirmed findings:

1. The index scales approximately linearly with event count after capacity thresholds.
2. The `EventIndexEntry` objects are necessary but are not the whole cost. In the heap histogram they are 7.2 MB for 100k full entries, while arrays, map nodes, lists, optionals, strings, and timestamps dominate shallow object counts and bytes.
3. Unique secondary identifiers are the main measured multiplier: full unique data is about 3.3x the minimal published footprint at 100k (163.2 MB vs 49.4 MB).
4. Snapshot publication is a real retained-memory increment, especially with high-cardinality secondary indexes (about 46 MB at 100k full unique versus about 11 MB minimal).
5. Duplicate identifiers reduce key-map overhead substantially, but the shared bucket lists still retain one reference per event in each participating secondary index.
6. The current measurement does not isolate transient peak memory during `publishSnapshot()`. Because mutable structures and copied structures overlap during the method, peak can exceed the post-publication reading.

## Redesign decision

The evidence justifies treating `LocalMetadataIndex` as a candidate memory bottleneck for workloads approaching 100k events with high-cardinality identifiers. It does not justify implementing a redesign in this investigation. The full and minimal shapes differ by workload semantics, and no application retention or query workload was supplied. A redesign should require a representative workload and query benchmark first.

## Ranked optimization proposals (not implemented)

1. **Avoid full snapshot copying when safe, or use structural sharing / copy-on-write.** Expected benefit: largest reduction in snapshot overhead and publication spikes, especially for full unique indexes. Risk: high; must preserve stable cursor semantics, reader immutability, and writer concurrency guarantees.
2. **Store one primary entry with compact references for secondary indexes.** Expected benefit: reduce duplicated list/map scaffolding and secondary references. Risk: high; query paths and index rebuild/removal behavior become more complex.
3. **Make secondary indexes configurable by query requirement or retention mode.** Expected benefit: proportional reduction when a deployment does not use all five lookup dimensions. Risk: medium; configuration and query behavior must remain explicit and cannot silently make supported queries incomplete.
4. **Reuse or intern repeated identifier strings only when the workload proves repetition.** Expected benefit: meaningful for duplicate-heavy identifiers, little or negative benefit for unique IDs. Risk: medium; careless interning can move pressure to global pools or increase retention.
5. **Pre-size maps/lists from known recovery counts.** Expected benefit: less transient resizing/allocation and potentially modest steady-state capacity reduction. Risk: low to medium; requires reliable cardinality estimates and does not remove the duplicate object graph.

No optimization was implemented, and no production source, test, POM, dependency, or storage format was modified.
