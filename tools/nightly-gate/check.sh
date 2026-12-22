#!/usr/bin/env bash
# Nightly internal-build gate for release-beta.yml.
#
# Runs from the default-branch workflow revision, before any develop code is
# checked out. Resolves develop once, skips when a nightly-published-<sha>
# record exists, and otherwise requires the newest push run of ci.yml on
# develop for exactly that SHA to have succeeded. Writes sha= and publish= to
# $GITHUB_OUTPUT only when it reaches a decision:
#
#   publish=false  a 90-day record for this SHA exists — do not publish
#   publish=true   no record and CI is green — build and publish
#   anything else  non-zero exit and no output (missing record is not final,
#                  CI missing/pending/failed/cancelled is a failure)
#
# Requires: gh (GH_TOKEN), jq, GITHUB_REPOSITORY and GITHUB_OUTPUT.
set -euo pipefail

REPO="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}"
OUTPUT="${GITHUB_OUTPUT:?GITHUB_OUTPUT is required}"

fail() {
    echo "::error::$*" >&2
    exit 1
}

emit() {
    local sha="$1" publish="$2"
    {
        printf 'sha=%s\n' "$sha"
        printf 'publish=%s\n' "$publish"
    } >> "$OUTPUT"
}

REF="$(gh api "repos/$REPO/git/ref/heads/develop")" \
    || fail "cannot resolve develop"
SHA="$(jq -er '.object.sha' <<< "$REF")" \
    || fail "develop ref has no object.sha"
[[ "$SHA" =~ ^[0-9a-f]{40}$ ]] \
    || fail "develop SHA is not 40 hex characters: $SHA"

ARTIFACTS="$(gh api "repos/$REPO/actions/artifacts?name=nightly-published-$SHA&per_page=100")" \
    || fail "cannot list nightly records for $SHA"
FOUND="$(jq -r '
    if (.artifacts | type) != "array" then error("artifacts is not an array") else . end
    | if (.total_count | type) != "number" then error("total_count is not a number") else . end
    | . as $resp
    | ($resp.artifacts
       | map(
           if (.expired | type) != "boolean" then error("artifact.expired is not a boolean") else . end
           | if (.workflow_run | type) != "object" then error("artifact.workflow_run is not an object") else . end
           | if (.workflow_run.repository_id | type) != "number" then error("artifact.workflow_run.repository_id is not a number") else . end
           | if (.workflow_run.head_repository_id | type) != "number" then error("artifact.workflow_run.head_repository_id is not a number") else . end
           | ((.expired == false) and (.workflow_run.repository_id == .workflow_run.head_repository_id))
         )) as $valid
    | if ($valid | any) then true
      elif $resp.total_count > ($valid | length) then error("artifact page is incomplete")
      else false
      end
' <<< "$ARTIFACTS")" || fail "invalid artifacts response for $SHA"

if [ "$FOUND" = "true" ]; then
    echo "nightly: $SHA already published; skipping"
    emit "$SHA" false
    exit 0
fi

[ "$FOUND" = "false" ] || fail "invalid artifacts response for $SHA"

RUNS="$(gh api "repos/$REPO/actions/workflows/ci.yml/runs?branch=develop&event=push&head_sha=$SHA&per_page=100")" \
    || fail "cannot list ci.yml runs for $SHA"
LATEST="$(jq -r '
    if (.workflow_runs | type) != "array" then error("workflow_runs is not an array") else . end
    | .workflow_runs
    | if length == 0 then "none"
      else
        ( map(
            if (.run_number | type) != "number" then error("run.run_number is not a number") else . end
            | if (.status | type) != "string" then error("run.status is not a string") else . end
            | if ((.conclusion | type) != "string" and (.conclusion != null)) then error("run.conclusion is neither a string nor null") else . end
          )
          | max_by(.run_number)
          | "\(.status)/\(.conclusion // "null")" )
      end
' <<< "$RUNS")" || fail "invalid ci.yml runs response for $SHA"

[ "$LATEST" != "none" ] || fail "no push run of ci.yml on develop for $SHA (missing)"
[ "$LATEST" = "completed/success" ] \
    || fail "ci.yml on develop for $SHA is $LATEST"

echo "nightly: $SHA is green and unpublished; publishing"
emit "$SHA" true
