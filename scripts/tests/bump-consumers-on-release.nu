# bump-consumers-on-release.nu — the kap release tail. Unit: the run
# classifier and the two gh-JSON row parsers (the script's only pure logic).
# E2E: the structural proof lives beside this file
# (bump-consumers-on-release-structural.nu) — executing the script would
# create a release, wait on repo1 and push into three real repos; it has no
# dry-run, and its PATH prepend (`/opt/homebrew/bin` at index 0) defeats a
# stub. No safe invocation exists, so none was invented.
# kind: unit
use std/assert
use ../bump-consumers-on-release.nu [classify-run parse-run-row parse-publish-row]

export type Phase = string
export type MaybeText = oneof<string, nothing>
export type Verdict = record<conclusion: MaybeText, status: MaybeText>
export type RunRow = record<id: int, conclusion: MaybeText>
export type PublishRow = record<id: int, conclusion: MaybeText, headBranch: string>

type GhRunJson = record<databaseId: string, conclusion: MaybeText>
type GhPublishJson = record<databaseId: int, conclusion: MaybeText, headBranch: string>

# ── classify-run: only the run's own terminal conclusion decides ────────
let unknown: Phase = (classify-run null)
assert equal $unknown 'unknown' "no snapshot is unknown, never failed"

let green: Verdict = {conclusion: 'success', status: 'completed'}
assert equal (classify-run $green) 'success'

let running: Verdict = {conclusion: null, status: 'in_progress'}
assert equal (classify-run $running) 'pending' "a running run is never a failure"

let red: Verdict = {conclusion: 'failure', status: 'completed'}
assert equal (classify-run $red) 'failed'

let queued: Verdict = {conclusion: null, status: 'queued'}
assert equal (classify-run $queued) 'failed' "documented semantics: only in_progress is pending"

let cancelled: Verdict = {conclusion: 'cancelled', status: 'completed'}
assert equal (classify-run $cancelled) 'failed'

# ── parse-run-row: databaseId -> int, conclusion kept as-is ─────────────
let ciJson: GhRunJson = {databaseId: '12345', conclusion: null}
let ci: RunRow = (parse-run-row $ciJson)
assert equal $ci.id 12345
assert equal $ci.conclusion null

let doneJson: GhRunJson = {databaseId: '99', conclusion: 'success'}
let done: RunRow = (parse-run-row $doneJson)
assert equal $done.id 99
assert equal $done.conclusion 'success'

# ── parse-publish-row: the tag rides headBranch ─────────────────────────
let pubJson: GhPublishJson = {databaseId: 7, conclusion: 'success', headBranch: 'v5.3.0'}
let pub: PublishRow = (parse-publish-row $pubJson)
assert equal $pub.id 7
assert equal $pub.conclusion 'success'
assert equal $pub.headBranch 'v5.3.0'

let pubRunning: GhPublishJson = {databaseId: 8, conclusion: null, headBranch: 'v5.4.0'}
let pending: PublishRow = (parse-publish-row $pubRunning)
assert equal $pending.id 8
assert equal $pending.conclusion null

print 'bump-consumers-on-release.nu ok — classifier + row parsers unit; e2e BLOCKED (release/push side effects)'
