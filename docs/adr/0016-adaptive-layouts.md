# VADR-0016: Design for adaptive windows by default

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Phones in landscape, tablets, foldables and resized windows offer different
amounts of usable space. Device type alone cannot tell a screen whether its
list and detail content fit side by side.

## Decision

Design each screen for available window space from the start. Use Navigation3
pane metadata and adaptive list-detail layouts where content benefits from
multiple panes. Preserve navigation and user state as the window changes.

## Consequences

Some screens remain single-pane. Check compact and expanded windows, rotation
and back behavior, including the transition from a visible detail pane to
a separate destination.

**Evidence:** `4da241b`, `4eb70d8`,
[Router](../../app/src/main/java/app/versta/translate/ui/component/Router.kt).
