#!/usr/bin/env bash
# Offline tests for tools/nightly-gate/check.sh.
#
# A fake gh on PATH mirrors the server-side filters the real API applies
# (artifact name, run branch/event/head_sha), then pages newest-first (default
# 30). Unknown endpoints and unexpected commands are rejected, requests are
# logged, and per-endpoint faults can be injected. No network access.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
CHECK="$HERE/check.sh"
REPO="Versta/Android"
REPO_ID=424242
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

export FAKE_STATE="$WORK/state"
export GITHUB_REPOSITORY="$REPO"
export GH_TOKEN="test-token"
mkdir -p "$WORK/bin" "$FAKE_STATE"
export PATH="$WORK/bin:$PATH"

sha_a="$(printf 'a%.0s' {1..40})"
sha_b="$(printf 'b%.0s' {1..40})"
OUT="$WORK/out"
export GITHUB_OUTPUT="$OUT"

write_fake_gh() {
    cat > "$WORK/bin/gh" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
state="${FAKE_STATE:?}"
printf '%s\n' "$*" >> "$state/requests.log"
[ "${1:-}" = "api" ] || { echo "fake gh: only 'api' is supported" >&2; exit 1; }
shift
endpoint="${1:-}"
base="${endpoint%%\?*}"
query=""
[ "$endpoint" = "$base" ] || query="${endpoint#*\?}"

param() {
    local key="$1" pair
    [ -n "$query" ] || return 0
    local IFS='&'
    for pair in $query; do
        if [ "${pair%%=*}" = "$key" ]; then
            printf '%s' "${pair#*=}"
            return 0
        fi
    done
}

if [ -f "$state/fault.json" ] \
    && jq -e --arg p "$base" '.path_contains as $c | $p | contains($c)' \
        "$state/fault.json" >/dev/null 2>&1; then
    mode="$(jq -r '.mode' "$state/fault.json")"
    case "$mode" in
        error) echo "fake gh: simulated API error" >&2; exit 1 ;;
        invalid_json) printf '{invalid json'; exit 0 ;;
        empty) printf ''; exit 0 ;;
        not_array) printf '{"total_count":0,"artifacts":null,"workflow_runs":null}'; exit 0 ;;
        *) echo "fake gh: unknown fault mode: $mode" >&2; exit 1 ;;
    esac
fi

repo_dir="repos/$GITHUB_REPOSITORY"
case "$base" in
    "$repo_dir/git/ref/heads/develop")
        cat "$state/ref.json"
        if [ -f "$state/next_ref.json" ]; then
            mv "$state/next_ref.json" "$state/ref.json"
        fi
        ;;
    "$repo_dir/actions/artifacts")
        name="$(param name)"
        per="$(param per_page)"
        per="${per:-30}"
        jq --arg name "$name" --argjson per "$per" '
            [ .[] | select($name == "" or .name == $name) ]
            | sort_by(.id) | reverse
            | . as $all
            | {total_count: ($all | length), artifacts: $all[:$per]}
        ' "$state/artifacts.json"
        ;;
    "$repo_dir/actions/workflows/ci.yml/runs")
        branch="$(param branch)"
        event="$(param event)"
        head="$(param head_sha)"
        per="$(param per_page)"
        per="${per:-30}"
        jq --arg branch "$branch" --arg event "$event" --arg head "$head" \
           --argjson per "$per" '
            [ .[] | select(($branch == "" or .head_branch == $branch)
                           and ($event == "" or .event == $event)
                           and ($head == "" or .head_sha == $head)) ]
            | sort_by(.run_number) | reverse
            | . as $all
            | {total_count: ($all | length), workflow_runs: $all[:$per]}
        ' "$state/runs.json"
        ;;
    *)
        echo "fake gh: unknown endpoint: $base" >&2
        exit 1
        ;;
esac
FAKE
    chmod +x "$WORK/bin/gh"
}

fail() {
    echo "FAIL: $*" >&2
    exit 1
}

reset_state() {
    rm -rf "$FAKE_STATE"
    mkdir -p "$FAKE_STATE"
    set_ref "$sha_a"
    printf '[]\n' > "$FAKE_STATE/artifacts.json"
    printf '[]\n' > "$FAKE_STATE/runs.json"
    : > "$FAKE_STATE/requests.log"
    next_id=1
    publishes=0
}

set_ref() {
    printf '{"object":{"sha":"%s","type":"commit"}}' "$1" > "$FAKE_STATE/ref.json"
}

add_artifact() { # name expired repository_id head_repository_id id
    jq --arg name "$1" --argjson expired "$2" --argjson repo "$3" \
       --argjson head "$4" --argjson id "$5" '
        . + [{name: $name, expired: $expired, id: $id,
              workflow_run: {repository_id: $repo, head_repository_id: $head}}]
    ' "$FAKE_STATE/artifacts.json" > "$FAKE_STATE/artifacts.tmp" \
        && mv "$FAKE_STATE/artifacts.tmp" "$FAKE_STATE/artifacts.json"
}

add_run() { # run_number status conclusion head_sha branch event
    jq --argjson n "$1" --arg status "$2" --arg conclusion "$3" \
       --arg head "$4" --arg branch "$5" --arg event "$6" '
        . + [{run_number: $n, status: $status,
              conclusion: (if $conclusion == "null" then null else $conclusion end),
              head_sha: $head, head_branch: $branch, event: $event}]
    ' "$FAKE_STATE/runs.json" > "$FAKE_STATE/runs.tmp" \
        && mv "$FAKE_STATE/runs.tmp" "$FAKE_STATE/runs.json"
}

set_fault() { # path_contains mode
    jq -n --arg p "$1" --arg m "$2" '{path_contains: $p, mode: $m}' \
        > "$FAKE_STATE/fault.json"
}

gate() {
    : > "$OUT"
    set +e
    bash "$CHECK" > "$WORK/gate.log" 2>&1
    GATE_RC=$?
    set -e
    GATE_SHA=""
    GATE_PUBLISH=""
    if [ -s "$OUT" ]; then
        GATE_SHA="$(sed -n 's/^sha=//p' "$OUT")"
        GATE_PUBLISH="$(sed -n 's/^publish=//p' "$OUT")"
    fi
}

expect_publish() { # label sha
    gate
    [ "$GATE_RC" -eq 0 ] \
        || fail "$1: exit $GATE_RC, expected 0 ($(tr '\n' ' ' < "$WORK/gate.log"))"
    [ "$GATE_PUBLISH" = "true" ] \
        || fail "$1: publish='$GATE_PUBLISH', expected true"
    [ "$GATE_SHA" = "$2" ] || fail "$1: sha='$GATE_SHA', expected $2"
}

expect_skip() { # label sha
    gate
    [ "$GATE_RC" -eq 0 ] \
        || fail "$1: exit $GATE_RC, expected 0 ($(tr '\n' ' ' < "$WORK/gate.log"))"
    [ "$GATE_PUBLISH" = "false" ] \
        || fail "$1: publish='$GATE_PUBLISH', expected false"
    [ "$GATE_SHA" = "$2" ] || fail "$1: sha='$GATE_SHA', expected $2"
}

expect_fail() { # label
    gate
    [ "$GATE_RC" -ne 0 ] || fail "$1: expected non-zero exit, got 0"
    [ ! -s "$OUT" ] || fail "$1: expected no GITHUB_OUTPUT, got: $(cat "$OUT")"
}

expect_fail_with() { # label log_substring
    expect_fail "$1"
    grep -Fq -- "$2" "$WORK/gate.log" \
        || fail "$1: gate.log lacks '$2' ($(tr '\n' ' ' < "$WORK/gate.log"))"
}

count_requests() { # substring
    grep -c -F -- "$1" "$FAKE_STATE/requests.log" || true
}

request_total() {
    wc -l < "$FAKE_STATE/requests.log" | tr -d ' '
}

publish_once() { # sha upload_ok — record lands before the AAB upload
    publishes=$((publishes + 1))
    add_artifact "nightly-published-$1" false "$REPO_ID" "$REPO_ID" "$next_id"
    next_id=$((next_id + 1))
    [ "$2" -eq 1 ]
}

write_fake_gh

# T1: a new SHA with green CI publishes and reports the full SHA.
reset_state
set_ref "$sha_a"
add_run 10 completed success "$sha_a" develop push
expect_publish "T1 new SHA, green CI" "$sha_a"
[ "$(count_requests "/git/ref/heads/develop")" -eq 1 ] || fail "T1: expected one ref lookup"

# T2: a recorded SHA stays skipped for 120 nights, with 250 newer unrelated
# fork artifacts (not records, past the per_page=100 page), using one artifact
# lookup per night. Removing the name filter crowds the record out of the page.
reset_state
set_ref "$sha_a"
add_artifact "nightly-published-$sha_a" false "$REPO_ID" "$REPO_ID" "$next_id"
next_id=$((next_id + 1))
for ((i = 0; i < 250; i++)); do
    add_artifact "unrelated-$i" false 111 222 "$next_id"
    next_id=$((next_id + 1))
done
for ((night = 1; night <= 120; night++)); do
    : > "$FAKE_STATE/requests.log"
    expect_skip "T2 night $night" "$sha_a"
    [ "$(request_total)" -eq 2 ] || fail "T2 night $night: expected ref + one artifact lookup, got $(request_total) requests"
    [ "$(count_requests "/actions/artifacts")" -eq 1 ] || fail "T2 night $night: no artifact lookup"
    [ "$(count_requests "/ci.yml/runs")" -eq 0 ] || fail "T2 night $night: unexpected CI lookup"
done

# T3: a green run for an unrecorded SHA survives 150 newer failed runs for
# other SHAs because head_sha filters server-side before pagination.
reset_state
set_ref "$sha_a"
for ((i = 0; i < 150; i++)); do
    add_run $((100 + i)) completed failure "$sha_b" develop push
done
add_run 50 completed success "$sha_a" develop push
expect_publish "T3 green behind newer other-SHA failures" "$sha_a"
[ "$(count_requests "head_sha=$sha_a")" -eq 1 ] || fail "T3: expected the head_sha filter in the request"
[ "$(count_requests "/ci.yml/runs")" -eq 1 ] || fail "T3: expected one CI lookup"

# T4: an AAB upload failure keeps the record; the re-run does not publish.
reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_a" develop push
expect_publish "T4 first run" "$sha_a"
publish_once "$sha_a" 0 || true
[ "$publishes" -eq 1 ] || fail "T4: first publish not counted"
: > "$FAKE_STATE/requests.log"
expect_skip "T4 re-run after AAB failure" "$sha_a"
[ "$publishes" -eq 1 ] || fail "T4: re-run published again"
[ "$(count_requests "/ci.yml/runs")" -eq 0 ] || fail "T4: re-run queried CI"

# T5: A→B→A—the recorded A is skipped, B publishes.
reset_state
add_run 1 completed success "$sha_a" develop push
add_run 2 completed success "$sha_b" develop push
set_ref "$sha_a"
expect_publish "T5 publish A" "$sha_a"
publish_once "$sha_a" 1 || fail "T5: publish_once A"
set_ref "$sha_b"
expect_publish "T5 publish B" "$sha_b"
publish_once "$sha_b" 1 || fail "T5: publish_once B"
set_ref "$sha_a"
expect_skip "T5 A→B→A skip" "$sha_a"
[ "$publishes" -eq 2 ] || fail "T5: expected two publishes, got $publishes"

# T6: an expired (or never uploaded) record allows a publish only when green.
reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_a" develop push
add_artifact "nightly-published-$sha_a" true "$REPO_ID" "$REPO_ID" "$next_id"
expect_publish "T6 expired record, green CI" "$sha_a"

reset_state
set_ref "$sha_a"
add_run 1 completed failure "$sha_a" develop push
expect_fail "T6 no record, red CI"

reset_state
set_ref "$sha_a"
add_run 1 completed failure "$sha_a" develop push
add_artifact "nightly-published-$sha_a" true "$REPO_ID" "$REPO_ID" "$next_id"
expect_fail "T6 expired record, red CI"

# T7: the newest run wins — an older green does not mask a newer non-green.
for state in "completed failure" "completed cancelled" "queued null" "in_progress null"; do
    reset_state
    set_ref "$sha_a"
    add_run 1 completed success "$sha_a" develop push
    set -- $state
    add_run 2 "$1" "$2" "$sha_a" develop push
    expect_fail "T7 newest $1/$2"
done

# T8: an older failure is superseded by a newer green.
reset_state
set_ref "$sha_a"
add_run 1 completed failure "$sha_a" develop push
add_run 2 completed success "$sha_a" develop push
expect_publish "T8 newest green" "$sha_a"

# T9: no run, or green only on another SHA, branch or event — fail.
reset_state
set_ref "$sha_a"
expect_fail "T9 no run"

reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_b" develop push
expect_fail "T9 green on another SHA"

reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_a" main push
expect_fail "T9 green on another branch"

reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_a" develop pull_request
expect_fail "T9 green on another event"

# T10: a record short-circuits before CI, even when CI is red.
reset_state
set_ref "$sha_a"
add_artifact "nightly-published-$sha_a" false "$REPO_ID" "$REPO_ID" "$next_id"
add_run 1 completed failure "$sha_a" develop push
expect_skip "T10 record exists, red CI" "$sha_a"
[ "$(count_requests "/ci.yml/runs")" -eq 0 ] || fail "T10: queried CI despite the record"

# T11: a same-named artifact from a fork is not a record.
reset_state
set_ref "$sha_a"
add_artifact "nightly-published-$sha_a" false 111 222 "$next_id"
add_run 1 completed success "$sha_a" develop push
expect_publish "T11 fork artifact ignored" "$sha_a"

# T12: each call rejects API errors, invalid JSON and wrong structure without
# writing a decision.
reset_state
set_ref "$sha_a"
set_fault "/git/ref/heads/develop" error
expect_fail "T12 ref API error"

reset_state
set_ref "$sha_a"
set_fault "/git/ref/heads/develop" invalid_json
expect_fail "T12 ref invalid JSON"

reset_state
printf '{"object":{"sha":"deadbeef"}}' > "$FAKE_STATE/ref.json"
expect_fail "T12 ref bad SHA"

reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_a" develop push
set_fault "/actions/artifacts" error
expect_fail_with "T12 artifacts API error" "cannot list nightly records"

reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_a" develop push
set_fault "/actions/artifacts" invalid_json
expect_fail_with "T12 artifacts invalid JSON" "invalid artifacts response"

reset_state
set_ref "$sha_a"
add_run 1 completed success "$sha_a" develop push
set_fault "/actions/artifacts" empty
expect_fail_with "T12 artifacts empty body" "invalid artifacts response"

reset_state
set_ref "$sha_a"
set_fault "/actions/artifacts" not_array
expect_fail_with "T12 artifacts non-array list" "invalid artifacts response"

reset_state
set_ref "$sha_a"
printf '[{"name":"nightly-published-%s","expired":false,"id":1,"workflow_run":{"repository_id":1}}]' \
    "$sha_a" > "$FAKE_STATE/artifacts.json"
expect_fail_with "T12 artifacts missing head_repository_id" "invalid artifacts response"

reset_state
set_ref "$sha_a"
set_fault "/actions/workflows/ci.yml/runs" error
expect_fail "T12 runs API error"

reset_state
set_ref "$sha_a"
set_fault "/actions/workflows/ci.yml/runs" invalid_json
expect_fail "T12 runs invalid JSON"

reset_state
set_ref "$sha_a"
printf '[{"run_number":"ten","status":"completed","conclusion":"success","head_sha":"%s","head_branch":"develop","event":"push"}]' \
    "$sha_a" > "$FAKE_STATE/runs.json"
expect_fail_with "T12 runs wrong structure" "invalid ci.yml runs response"

# T13: develop moves after the single resolution; the first SHA is kept.
reset_state
set_ref "$sha_a"
printf '{"object":{"sha":"%s","type":"commit"}}' "$sha_b" > "$FAKE_STATE/next_ref.json"
add_run 1 completed success "$sha_a" develop push
expect_publish "T13 HEAD moves after resolution" "$sha_a"
[ "$(count_requests "/git/ref/heads/develop")" -eq 1 ] || fail "T13: expected exactly one ref request"
[ "$(count_requests "$sha_b")" -eq 0 ] || fail "T13: the moved SHA leaked into a request"

# T14: a valid record pushed off the first page by 100 newer same-named fork
# artifacts fails closed instead of treating the SHA as unpublished.
reset_state
set_ref "$sha_a"
add_artifact "nightly-published-$sha_a" false "$REPO_ID" "$REPO_ID" "$next_id"
next_id=$((next_id + 1))
for ((i = 0; i < 100; i++)); do
    add_artifact "nightly-published-$sha_a" false 111 222 "$next_id"
    next_id=$((next_id + 1))
done
add_run 1 completed success "$sha_a" develop push
expect_fail_with "T14 record beyond an incomplete page" "invalid artifacts response"

echo "nightly-gate: all cases passed"
