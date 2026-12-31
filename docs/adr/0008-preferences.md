# VADR-0008: Separate user preferences from installed data

**Status:** Accepted · **Origin:** Retrospective · **Implementation:** Implemented

## Context

A preferred language pair or beam count expresses a user choice. Whether a
pair has usable files is a fact about the installation. These have different
lifetimes and consistency requirements.

## Decision

Use DataStore Preferences for settings, with defaults and reads exposed
through repository ports. Store relational data in [SQLDelight](0007-sqldelight.md).
Do not introduce a parallel SharedPreferences store.

## Consequences

Changing a setting need not change the relational schema. The two stores have
no shared transaction: callers must handle an unset preference or a selection
whose model was removed.

**Evidence:** [LanguagePreferenceRepository](../../app/src/main/java/app/versta/translate/adapter/outbound/LanguagePreferenceRepository.kt),
[DataStore implementation](../../app/src/main/java/app/versta/translate/adapter/outbound/LanguagePreferenceDataStoreRepository.kt).
