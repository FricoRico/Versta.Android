# VADR-0012: Make CPU execution the inference baseline

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Versta targets devices with different accelerators and drivers. The history
records GPU experiments but supplies no comparative results that establish
a universal win or loss.

## Decision

Provide a CPU path first. Adopt GPU inference for a workload when device
measurements show a worthwhile benefit. Compare the same model and inputs,
including setup and data transfer, sustained latency, memory, heat and output
quality. Preserve the CPU path on unsupported hardware.

## Consequences

CPU execution simplifies compatibility but can leave acceleration unused.
This decision covers model execution. [GL camera rendering](0032-camera-compositing.md)
serves a separate frame synchronization requirement.

**Evidence:** `c42a7bb`, `1eda55f`,
[current MNN backends](../../app/native/jni/third_party/mnn.cmake).
