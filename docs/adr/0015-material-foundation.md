# VADR-0015: Build Versta's identity on Material 3 Expressive

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

The app needs recognizable Android interactions across translation, camera,
speech and settings while maintaining a distinct product identity.

## Decision

Use Compose Material 3 Expressive as the design system foundation. Express
Versta's identity through the app theme, typography, spacing, motion and
purposeful components. Extend Material behavior where it fits the interaction.

## Consequences

Shared decisions can change centrally. Custom controls must account for the
interaction states, accessibility semantics and input behavior that standard
controls would otherwise provide. Keep visual specifications with the design
system so they can evolve independently.

**Evidence:** [theme](../../app/src/main/java/app/versta/translate/ui/theme/Theme.kt),
[typography](../../app/src/main/java/app/versta/translate/ui/theme/Type.kt),
[spacing](../../app/src/main/java/app/versta/translate/ui/theme/Spacing.kt).
