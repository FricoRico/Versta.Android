# VADR-0022: Keep inference and user content on the device

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Travelers may have no connection. Translating typed text, camera images
and conversations also gives the app access to sensitive information.
Adding in-app downloads required Internet permission without changing the
privacy commitment.

## Decision

Run translation, recognition and synthesis locally. Once the relevant
models are installed, all these operations work offline. Limit app network
access to explicit user-initiated model downloads and updates, including
their verification data. No analytics, telemetry or remote inference.

## Consequences

Missing models require an install or import, never an automatic cloud
fallback. Catalog preparation happens [during the build](0024-baked-catalogs.md).
User-directed export is distinct from automatic reporting; [diagnostics](0036-local-diagnostics.md)
stay local by default.

**Evidence:** `d94b190`, `d8edd60`, [project commitments](../../AGENTS.md#project-identity),
[in-app policy](../../app/src/main/res/values/privacy_policy.xml).
