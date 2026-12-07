#!/Users/lattenero/.local/bin/nu-nightly
# bump-consumers-on-release.nu — the kap release tail, fully reactive.
#
# Waits for kap CI on master to go green, creates the GitHub release (the
# publish workflow's trigger), waits for that workflow to succeed, then bumps
# the consumer catalogs to the released version and pushes them.
#
# Reactivity law (~/Projects/nushell-kb/notes/reactive-jobs.md #1): the
# waiting lives in `gh run watch` running INSIDE a job — the thread blocks on
# the child, never spins — and the main thread sleeps in `job recv --timeout`,
# where the timeout IS the failure signal. There is no sleep anywhere.
#
# Usage:
#   nu scripts/bump-consumers-on-release.nu                 # 5.2.1 → 5.3.0
#   nu scripts/bump-consumers-on-release.nu --to 5.4.0 --from 5.3.0
#
# Every phase prints one honest line; a refused repo is named, never skipped
# silently. Re-running is safe: finished stages pass through.
#
# Externals resolve through a PATH prepend in main: the tab this runs in does
# not inherit the interactive PATH (measured 13/11 — `gh` vanished in a bare
# nu-nightly).
#
# aliases: strict

type VersionText = string
type RepoListText = string
type PhaseName = string
type LogMessage = string
type RunId = int
type Budget = duration
type JobId = int
type OkFlag = bool
type ExitCode = int
type StdoutText = string
type StderrText = string
type ProcessResult = record<exit_code: ExitCode, stdout: StdoutText, stderr: StderrText>
type MaybeConclusion = oneof<string, nothing>
type RunRow = record<id: RunId, conclusion: MaybeConclusion>
type PublishRow = record<id: RunId, conclusion: MaybeConclusion, headBranch: VersionText>
type PublishRows = list<PublishRow>
type RunVerdict = record<conclusion: MaybeConclusion, status: MaybeConclusion>
type MaybeRunVerdict = oneof<RunVerdict, nothing>
type RunPhase = string
type RepoRoot = path
type RepoName = string
type RepoList = list<RepoName>
type DirPath = path
type CatalogPath = path
type PorcelainText = string
type BranchName = string
type RegexText = string
type PinText = string
type PinLine = string
type PinLines = list<PinLine>
type CommitMessage = string
type ModuleName = string
type ModuleNames = list<ModuleName>
type Attempts = int
type DelaySecs = int
type PomUrl = string
type ProbeResult = record<module: ModuleName, ok: OkFlag>
type ProbeResults = list<ProbeResult>
type BumpLine = string
type BumpLines = list<BumpLine>
type WatchDone = record<ok: OkFlag>
# boundary: gh prints JSON on stdout; its fields cross here once, inside the parse helpers below.
type GhJson = any
# boundary: the job mailbox hands back a runtime message; its one field is parsed once into WatchDone.
type MailboxMessage = any

const DEFAULT_FROM: VersionText = "5.2.1"
const DEFAULT_TO: VersionText = "5.3.0"
const DEFAULT_REPOS: RepoListText = "zcode-bot-kotlin,agent-brain,whatsdigest-kt"
const GH_BUDGET: Budget = 2hr
const REPO_ROOT: RepoRoot = "/Users/lattenero/Projects"

def log [phase: PhaseName, msg: LogMessage]: nothing -> nothing {
    print $"[(date now | format date '%H:%M:%S')] ($phase) :: ($msg)"
}

# Classify one run snapshot: only the run's OWN terminal conclusion decides;
# a running or unknown snapshot is never a failure.
export def classify-run [verdict: MaybeRunVerdict]: nothing -> RunPhase {
    if $verdict == null { return 'unknown' }
    if $verdict.conclusion == 'success' { return 'success' }
    if $verdict.status == 'in_progress' { return 'pending' }
    'failed'
}

# Block until the gh watch inside the job resolves; the budget is the failure
# signal. The watcher's exit code is NOT the verdict: transient gh/API failures
# reported a green run as failed twice (5.8.0 and 5.9.0). On a failed watch,
# RE-ATTACH — the watch itself is the event-bound wait — up to three times; a
# still-running or unknown run is never a failure, and only the run's OWN
# terminal conclusion decides. An unconfirmable run errors honestly instead
# of claiming the CI failed.
def watch-run [run_id: RunId, what: PhaseName]: nothing -> OkFlag {
    for attempt in 1..3 {
        let label: LogMessage = $"($what) #($attempt)"
        let id: JobId = (job spawn --description $label {
            let result: ProcessResult = (gh run watch $run_id --exit-status | complete)
            let done: WatchDone = {ok: ($result.exit_code == 0)}
            $done | job send 0
        })
        let mail: MailboxMessage = (try { job recv --timeout $GH_BUDGET } catch {
            job kill $id
            error make {msg: $"($what): no verdict within ($GH_BUDGET) — treating as a failure"}
        })
        let done: WatchDone = {ok: ($mail.ok | into bool)}
        if $done.ok { return true }
        let verdict: MaybeRunVerdict = (try {
            gh run view $run_id --json conclusion,status | ansi strip | from json
        } catch { null })
        let phase: RunPhase = (classify-run $verdict)
        if $phase == 'success' { return true }
        if $phase == 'pending' { continue }
        if $phase == 'failed' { return false }
    }
    error make {msg: $"($what): could not confirm run ($run_id) after 3 watches — check it manually"}
    false # unreachable; the declared output type needs a bool tail
}

# One run row out of gh's JSON: the id and its conclusion (null while running).
export def parse-run-row [row: GhJson]: nothing -> RunRow {
    {id: ($row.databaseId | into int), conclusion: $row.conclusion}
}

# Latest CI run on master.
def latest-ci-run []: nothing -> RunRow {
    let rows: GhJson = (gh run list --workflow CI --branch master --limit 1 --json databaseId,conclusion | ansi strip | from json)
    parse-run-row ($rows | first)
}

def ensure-release [tag: VersionText]: nothing -> nothing {
    let existing: ProcessResult = (gh release view $tag --json tagName --jq '.tagName' | complete)
    if ($existing.exit_code == 0) {
        log 'release' $"already published — the publish workflow was triggered before"
        return
    }
    log 'release' $"creating ($tag) — this triggers the publish workflow"
    gh release create $tag --generate-notes --title $tag | complete | ignore
}

# One publish row out of gh's JSON, tagged with the branch the run belongs to.
export def parse-publish-row [row: GhJson]: nothing -> PublishRow {
    {id: ($row.databaseId | into int), conclusion: $row.conclusion, headBranch: ($row.headBranch | into string)}
}

# Publish workflow run for the release tag (runs triggered by a release carry
# the tag as their headBranch).
def latest-publish-run [tag: VersionText]: nothing -> RunRow {
    let rows: GhJson = (gh run list --workflow publish.yml --limit 10 --json databaseId,conclusion,headBranch | ansi strip | from json)
    let parsed: PublishRows = ($rows | each {|row| parse-publish-row $row})
    let tagged: PublishRows = ($parsed | where headBranch == $tag)
    if ($tagged | is-empty) {
        error make {msg: $"no publish workflow run for ($tag) — was the release actually published?"}
    }
    let hit: PublishRow = ($tagged | first)
    {id: $hit.id, conclusion: $hit.conclusion}
}

# Waits for repo1 to SERVE the release's POMs before the consumers bump.
# curl's own retry IS the wait — one HEAD per attempt, the delay between
# them, the exit code the verdict; no sleep loop, no spin. The bump goes out
# only after this gate: a bump before the sync turns every consumer's CI red
# on 404/429 (measured on 5.7.0 and 5.8.0).
def wait-central [version: VersionText]: nothing -> OkFlag {
    let modules: ModuleNames = ["kap-core", "kap-stream"]
    let attempts: Attempts = 90      # 90 × 20 s = 30 min of sync lag
    let delaySecs: DelaySecs = 20
    let results: ProbeResults = ($modules | par-each {|module|
        let url: PomUrl = $"https://repo1.maven.org/maven2/io/github/damian-rafael-lattenero/($module)/($version)/($module)-($version).pom"
        let res: ProcessResult = (curl -sf -o /dev/null --retry $attempts --retry-delay $delaySecs --retry-all-errors --max-time 30 -I $url | complete)
        {module: $module, ok: ($res.exit_code == 0)}
    })
    let missing: ModuleNames = ($results | where {|r| not $r.ok } | get module)
    if ($missing | is-empty) {
        true
    } else {
        log 'central' $"still not served by repo1: ($missing | str join ', ')"
        false
    }
}

def bump-repo [repo: RepoName, from_v: VersionText, to_v: VersionText]: nothing -> BumpLine {
    let dir: DirPath = $"($REPO_ROOT)/($repo)"
    let cat: CatalogPath = $"($dir)/gradle/libs.versions.toml"
    if not ($cat | path exists) {
        return $"($repo) :: REFUSED — no version catalog at ($cat)"
    }
    let dirty: PorcelainText = (git -C $dir status --porcelain -- gradle/libs.versions.toml | complete | get stdout | str trim)
    if ($dirty | is-not-empty) {
        return $"($repo) :: REFUSED — the catalog has uncommitted changes"
    }
    let pin: PinLines = (open --raw $cat | lines | where {|line| $line =~ '^kap = '})
    if ($pin | is-empty) {
        return $"($repo) :: REFUSED — no 'kap =' pin in the catalog"
    }
    if ($pin | first | str contains $"\"($to_v)\"") {
        return $"($repo) :: ALREADY at ($to_v)"
    }
    let branch: BranchName = (git -C $dir branch --show-current | complete | get stdout | str trim)
    if $branch != 'master' {
        return $"($repo) :: REFUSED — on branch '($branch)', not master"
    }
    let pulled: ProcessResult = (git -C $dir pull --ff-only origin master | complete)
    if $pulled.exit_code != 0 {
        return $"($repo) :: REFUSED — pull --ff-only failed: ($pulled.stderr | str trim)"
    }
    let pattern: RegexText = $"^kap = \"($from_v)\""
    # pure nu: BSD sed takes the s/// SCRIPT, not the pattern (the old
    # `sed -i '' $pattern ...` died with "invalid command code ^")
    let new_pin: PinText = $"kap = \"($to_v)\""
    let updated: PinLines = (open --raw $cat | lines | each {|line|
        if ($line =~ $pattern) { $new_pin } else { $line }
    })
    (($updated | str join "\n") + "\n") | save --force $cat
    let after: PinLine = (open --raw $cat | lines | where {|line| $line =~ '^kap = '} | first)
    if not ($after | str contains $to_v) {
        return $"($repo) :: FAILED — the pin did not land: ($after)"
    }
    git -C $dir add gradle/libs.versions.toml
    # prose parens inside $"…" are CODE — the interpolation evaluates them
    # ("build(deps)" once tried to run a command named deps)
    let msg: CommitMessage = ('build(deps): kap ' + $from_v + ' → ' + $to_v)
    let committed: ProcessResult = (git -C $dir commit -m $msg | complete)
    if $committed.exit_code != 0 {
        return $"($repo) :: FAILED — commit: ($committed.stderr | str trim)"
    }
    let pushed: ProcessResult = (git -C $dir push | complete)
    if $pushed.exit_code != 0 {
        return $"($repo) :: FAILED — push: ($pushed.stderr | str trim)"
    }
    $"($repo) :: BUMPED ($from_v) → ($to_v) — committed and pushed"
}

# One CI phase to green: an already-green run passes through; otherwise the
# watcher is the event-bound wait, and a red run refuses through `failure`.
def ensure-green [run_id: RunId, phase: PhaseName, already: OkFlag, conclusion: MaybeConclusion, failure: LogMessage, green: LogMessage]: nothing -> nothing {
    if $already {
        log $phase $"run ($run_id) already green"
        return
    }
    log $phase $"watching run ($run_id) — conclusion: ($conclusion | default 'running')"
    let ok: OkFlag = (watch-run $run_id $phase)
    if not $ok { error make {msg: $failure} }
    log $phase $green
}

def main [
    --to: VersionText = $DEFAULT_TO          # the released kap version
    --from: VersionText = $DEFAULT_FROM      # the pin the consumers currently carry
    --repos: RepoListText = $DEFAULT_REPOS   # comma-separated consumer repos
]: nothing -> nothing {
    # The Ghostty tab runs a bare nu-nightly: no interactive PATH. The brew
    # bin carries gh and git; sed and curl are system-wide either way.
    $env.PATH = ($env.PATH | prepend '/opt/homebrew/bin')
    let repo_list: RepoList = ($repos | split row ',' | str trim)

    # ── Phase 1: kap CI on master ────────────────────────────────────────
    let ci: RunRow = (latest-ci-run)
    ensure-green $ci.id 'ci' ($ci.conclusion == 'success') $ci.conclusion $"CI run ($ci.id) FAILED — not tagging a red master" $"run ($ci.id) green"

    # ── Phase 2: the GitHub release (the publish workflow's trigger) ─────
    let tag: VersionText = $"v($to)"
    ensure-release $tag

    # ── Phase 3: the publish workflow ────────────────────────────────────
    let pub: RunRow = (latest-publish-run $tag)
    ensure-green $pub.id 'publish' ($pub.conclusion == 'success') $pub.conclusion $"publish run ($pub.id) FAILED — the consumers stay on ($from)" $"run ($pub.id) green — ($to) is uploading to Central"

    # ── Phase 4: Central availability — a GATE. The publish step validates
    #    the upload, but repo1's sync lags; the consumers bump only once the
    #    POMs are SERVED. A bump before the sync turns every consumer's CI red
    #    on 404/429 (measured on 5.7.0 and 5.8.0); a failed gate leaves the
    #    catalogs on ($from) and rerunning this script later is safe.
    if not (wait-central $to) {
        error make {msg: $"($to) is not served by repo1 within the budget — consumers stay on ($from); rerun this script later"}
    }
    log 'central' $"($to) is served by repo1"

    # ── Phase 5: the consumers ───────────────────────────────────────────
    let results: BumpLines = ($repo_list | each {|repo| bump-repo $repo $from $to })
    $results | each {|line| log 'consumers' $line } | ignore

    let failed: BumpLines = ($results | where {|line| ($line | str contains 'REFUSED') or ($line | str contains 'FAILED') })
    if ($failed | is-not-empty) {
        error make {msg: $"($failed | length) consumer(s) did not bump — see the lines above"}
    }
    log 'done' $"all consumers on kap ($to)"
}
