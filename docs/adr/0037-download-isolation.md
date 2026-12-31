# VADR-0037: Isolate download requests and protect installation

**Status:** Proposed · **Origin:** Retrospective · **Implementation:** Implemented

## Context

Queued models can require different workers and importers. A shared result
or tracking only the first work request can report the wrong outcome or
leave later requests running after cancellation.

## Decision

Give each request its own WorkManager ID, worker type and result. Track
retries separately from the logical task ID. Serialize transfers and imports
within the process. Before import, arbitrate cancellation and installation
by work ID: cancellation prevents import if it wins; a claimed install
continues if it wins.

## Consequences

Transfers wait their turn. Cancelling a group can leave a processing row
visible until installation finishes. The in-memory gate coordinates live
workers; it does not make file and database writes a durable transaction.

**Evidence:** `e00ada8`, `e002f67`,
[DownloadManager](../../app/src/main/java/app/versta/translate/core/model/DownloadManager.kt),
[runner](../../app/src/main/java/app/versta/translate/adapter/inbound/DownloadRunner.kt),
[gate tests](../../app/src/test/java/app/versta/translate/adapter/inbound/DownloadInstallGateTest.kt).
