# VADR-0033: Isolate speech synthesis requests

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Cancelling a coroutine does not necessarily interrupt a blocking native call.
A replaced request previously put late audio into a shared queue and its
cleanup could stop the next request.

## Decision

Give each speech request a job and chunk queue. Identify the current request
by generation. Discard stale audio, errors and state changes. Report readiness
only when synthesis is enabled, the chosen model loaded and the selected
voice bound successfully. Stop playback and work before closing the model.

## Consequences

Users can replace an utterance without hearing old chunks. Native work may
still need time to finish. Test replacement while an old call is blocked,
load and binding failures, disabling and teardown. Preserve these guarantees
when [extracting orchestration](0010-workflow-orchestration.md).

**Evidence:** `53cd884`,
[TextToSpeechViewModel](../../app/src/main/java/app/versta/translate/core/model/TextToSpeechViewModel.kt),
[request tests](../../app/src/test/java/app/versta/translate/core/model/TextToSpeechViewModelTest.kt).
