# VADR-0032: Composite the live overlay with its camera frame

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

A translation that trails its source text looks detached from the scene.
The camera implementation reports one to two frames of lag when geometry
travels through a coroutine collector before display.

## Decision

Use a single GL presentation pass. Compute the pose for the current frame
and apply it to the overlay before swapping the surface. Bake content when
it changes and warp the cached result on tracked frames. Keep asynchronous
translation completion separate from frame presentation.

## Consequences

The frame buffer is borrowed for the synchronous call only. Reject results
from an old capture epoch. Stills can use a separate presentation path.
When moving rendering out of the ViewModel, retain this same-frame contract
and check alignment under motion, reacquisition and reset.

**Evidence:** `e474f0b`,
[GL viewfinder](../../app/src/main/java/app/versta/translate/ui/component/VerstaGlSurfaceView.kt),
[camera pipeline](../../app/src/main/java/app/versta/translate/core/model/CameraTranslationViewModel.kt).
