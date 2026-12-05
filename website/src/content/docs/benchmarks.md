---
title: Benchmarks
description: How fast ohi LinkML generates SHACL and JSON Schema, compared with LinkML-Python.
head:
  - tag: title
    content: 'LinkML benchmarks: ohi LinkML vs LinkML-Python'
---

We benchmarked ohi LinkML against the reference [`linkml` Python package](https://github.com/linkml/linkml) by measuring the **throughput** (generations per second) of the SHACL and JSON Schema generators.


:::tip
**TL;DR:**
Across a diverse set of 11 real-world schemas, ohi LinkML was faster than LinkML (Python) in every tested scenario – on average by **64.6–181.2×**, depending on the generator and scenario.
:::

## Methodology

The benchmarks emulate two different usage patterns:

- **Cold start** – end-to-end generation invoked from the CLI. This emulates a workflow typical for CI scripts and interactive schema authoring, where the process starts, generates once, and exits.
- **Warm** – the generator runs repeatedly in a loop inside an interpreter/JIT. This emulates a persistent server application.

### Setup

- **Implementations:** ohi LinkML 0.18.8, and LinkML (Python) 1.12.1.
- **Runtimes:** OpenJDK 25.0.3+9-LTS and CPython 3.14.8.
- **Test bench:** NVIDIA DGX Spark (GB10, 10 Cortex-X925 and 10 Cortex-A725 cores), 128 GB LPDDR5X, Ubuntu 24.04 (Linux 6.17). Every benchmark ran on the 10 Cortex-X925 cores only.
- **Cold-start harness:** the [hyperfine](https://github.com/sharkdp/hyperfine) CLI tool, driving the ohi LinkML native binary (GraalVM CE Native Image 25.0.1+8.1) and the default LinkML (Python) CLI script.
- **Warm harness:** the [Java Microbenchmark Harness (JMH)](https://github.com/openjdk/jmh) for ohi LinkML and a plain Python script for LinkML (Python). Both implementations parse schemas and resolve imports in a set-up phase, so all models are in memory before measurement. Each scenario ran 5 warm-up + 10 measurement runs across 5 forks.

[Benchmark code and scripts](https://github.com/NeverBlink-OSS/ohi/tree/0714bfe1b2004a589be4202c96c77f63f3bb6e16/benchmark).

### Datasets

We collected 11 diverse LinkML schemas by browsing the [LinkML Schema Registry](https://linkml.io/linkml-registry/registry/) and public GitHub repositories. They span domains such as cybersecurity (`d3fend`, `iso27001`), finance (`cdm`), biology (`nmdc`, `crdch`, `include`), and energy (`tc57cim`). Several schemas required minor manual repairs (missing prefixes, invalid URIs). The full dataset is
published at [NeverBlink-labs/linkml-benchmark-schemas](https://github.com/NeverBlink-labs/linkml-benchmark-schemas/tree/788ec319c0a18c4fe96bd278b2eddb247979f234).

*Classes* and *Attributes* are the materialized (induced) totals.

| Schema    | Files | Size (KiB) | Classes | Attributes |
|-----------|------:|-----------:|--------:|-----------:|
| bridge2ai |     1 |       39.5 |      38 |        160 |
| cdm       |    37 |     2237.9 |     779 |       3245 |
| chem-dcat |     5 |      117.4 |      89 |        889 |
| crdch     |     1 |     1064.8 |      41 |        335 |
| d3fend    |     1 |     2591.3 |    4366 |       5250 |
| fluxnova  |    17 |      244.3 |     258 |       2765 |
| include   |     1 |       56.3 |      10 |        149 |
| iso27001  |     1 |      251.7 |      35 |        781 |
| nmdc      |    14 |      559.4 |      80 |       1655 |
| sssom     |     1 |       59.4 |       9 |        110 |
| tc57cim   |     1 |     2952.3 |    1528 |      34172 |

## Results

### Cold start

![Cold-start benchmark results](../../assets/throughput_cold.svg)

### Warm

![Warm benchmark results](../../assets/throughput_warm.svg)

### Summary

We define *speedup* as the ratio of ohi LinkML's throughput to LinkML (Python)'s throughput. The geometric mean speedup was:

| Scenario   | JSON Schema |     SHACL |
|------------|------------:|----------:|
| Cold start |   **64.6×** |  **78.4×** |
| Warm       |   **90.7×** | **181.2×** |

ohi LinkML was faster than LinkML (Python) in every tested scenario.

## Discussion and limitations

The speedup is far from uniform across datasets – in the warm JSON Schema benchmark it ranges from **37.7× to 392×** (an order of magnitude). These differences may stem from uneven feature coverage between the implementations, unoptimized code paths in ohi LinkML, or very text-heavy (hard-to-optimize) schemas. We plan to investigate these outliers in follow-up work.

For small datasets in the cold-start scenario, ohi LinkML is mainly limited by the startup time of its GraalVM-compiled binary (~4 ms on the test bench). Some schemas (e.g., `sssom`) were generated in only ~9 ms, making startup roughly half of the elapsed time.

---

- **Benchmark code and datasets:** [NeverBlink-labs/linkml-benchmark-schemas](https://github.com/NeverBlink-labs/linkml-benchmark-schemas)
- **Paper preprint**, with the earlier results of ohi LinkML 0.9.3: *[LinkML-Scala: a Robust, Fast, and Portable Implementation of LinkML](https://arxiv.org/abs/2607.22335)*
