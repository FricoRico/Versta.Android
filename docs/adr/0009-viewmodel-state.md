# VADR-0009: Expose ViewModel state as read-only StateFlow

**Status:** Accepted · **Origin:** New · **Implementation:** Partial

## Context

UI consumers need a current value after reattachment and a single owner
for mutations. Some ViewModels expose mutable flows directly, some publish
plain `Flow`, and camera overlays use Compose snapshot properties.

## Decision

Expose all observable ViewModel state as read-only `StateFlow`, including
dialog visibility and pending events with explicit consumption. Keep
`MutableStateFlow` private. Convert derived streams with `stateIn` and a
meaningful initial value. Internal pipelines and repository APIs may use `Flow`.

## Consequences

Consumers collect with lifecycle awareness and request changes via methods.
Transient actions need clear acknowledgement semantics. Keep synchronous
[live frame processing](0032-camera-compositing.md) in the renderer; routing
each frame through a collector would reintroduce overlay lag. The current
camera snapshot properties are migration debt.

**Evidence:** [TextTranslationViewModel](../../app/src/main/java/app/versta/translate/core/model/TextTranslationViewModel.kt),
[CameraTranslationViewModel](../../app/src/main/java/app/versta/translate/core/model/CameraTranslationViewModel.kt).
