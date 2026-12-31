# VADR-0005: Scope ViewModels to their UI owners

**Status:** Accepted · **Origin:** New · **Implementation:** Partial

## Context

`MainActivity` and `BubbleActivity` retrieve the same text ViewModel from
`ApplicationModule`. A bubble intent can therefore replace the main editor's
input. A ViewModel constructed and retained directly by the application has
no UI `ViewModelStore` to invoke `onCleared()` when that UI goes away.

## Decision

Share engines and repositories across UI owners. Obtain each ViewModel
through its activity or navigation owner's store. Keep input, results and
transient UI state local. Share persistent preferences through repositories.
Give the shared engine owner responsibility for its lifetime.

## Consequences

Rotation can retain the same state while independent windows have separate
sessions. Clearing a screen must release its work without closing an engine
another screen uses. Migrate existing application-held ViewModels in stages;
the license ViewModel already uses an activity factory.

**Evidence:** [MainActivity](../../app/src/main/java/app/versta/translate/MainActivity.kt),
[BubbleActivity](../../app/src/main/java/app/versta/translate/BubbleActivity.kt),
[composition root](../../app/src/main/java/app/versta/translate/MainApplication.kt).
