# VADR-0017: Extract reusable or independently meaningful components

**Status:** Accepted · **Origin:** New · **Implementation:** Implemented

## Context

Duplicated controls can drift across screens. Splitting every row into its own
composable can also make a screen hard to read and create speculative APIs.

## Decision

Extract a component when it has multiple consumers or represents a coherent
interaction that can be understood independently. Prefer state and event
parameters for reusable components. Keep simple, screen-specific composition
close to its caller.

## Consequences

A language selector is a useful component even before a second use. Two
similar-looking rows with different behavior need not share one configurable
API. Review the boundary when the callers start requiring unrelated flags.

**Evidence:** [component directory](../../app/src/main/java/app/versta/translate/ui/component),
[screen directory](../../app/src/main/java/app/versta/translate/ui/screen).
