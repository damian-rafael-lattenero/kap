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

const DEFAULT_FROM: string = "5.2.1"
const DEFAULT_TO: string = "5.3.0"
const DEFAULT_REPOS: string = "zcode-bot-kotlin,agent-brain,whatsdigest-kt"
const GH_BUDGET: duration = 2hr
const REPO_ROOT: string = "/Users/lattenero/Projects"

def log [phase: string, msg: string]: nothing -> nothing {
    print $"[(date now | format date '%H:%M:%S')] ($phase) :: ($msg)"
}

# Block until the gh watch inside the job resolves; the budget is the failure
# signal. The watcher's exit code is NOT the verdict: transient gh/API failures
# reported a green run as failed twice (5.8.0 and 5.9.0). On a failed watch,
# RE-ATTACH — the watch itself is the event-bound wait — up to three times; a
# still-running or unknown run is never a failure, and only the run's OWN
# terminal conclusion decides. An unconfirmable run errors honestly instead
# of claiming the CI failed.
def watch-run [run_id: int, what: string]: nothing -> bool {
    for attempt in 1..3 {
        let id: int = job spawn --description $"($what) #($attempt)" {
            let result: record = (gh run watch $run_id --exit-status | complete)
            {ok: ($result.exit_code == 0)} | job send 0
        }
        let msg: any = try { job recv --timeout $GH_BUDGET } catch {
            job kill $id
            error make {msg: $"($what): no verdict within ($GH_BUDGET) — treating as a failure"}
        }
        if ($msg.ok | into bool) { return true }
        let verdict: any = (try {
            gh run view $run_id --json conclusion,status | ansi strip | from json
        } catch { null })
        if $verdict != null {
            if $verdict.conclusion == 'success' { return true }
            if $verdict.status == 'in_progress' { continue }
            return false
        }
    }
    error make {msg: $"($what): could not confirm run ($run_id) after 3 watches — check it manually"}
    false # unreachable; the declared output type needs a bool tail
}

# Latest CI run on master: returns {id, conclusion} (conclusion null while running).
def latest-ci-run []: nothing -> record {
    let rows: list<record> = (gh run list --workflow CI --branch master --limit 1 --json databaseId,conclusion | ansi strip | from json)
    {id: ($rows | first | get databaseId), conclusion: ($rows | first | get conclusion)}
}

def ensure-release [tag: string]: nothing -> nothing {
    let existing: record = (gh release view $tag --json tagName --jq '.tagName' | complete)
    if ($existing.exit_code == 0) {
        log 'release' $"already published — the publish workflow was triggered before"
        return
    }
    log 'release' $"creating ($tag) — this triggers the publish workflow"
    gh release create $tag --generate-notes --title $tag | complete | ignore
}

# Publish workflow run for the release tag (runs triggered by a release carry
# the tag as their headBranch).
def latest-publish-run [tag: string]: nothing -> record {
    let rows: list<record> = (gh run list --workflow publish.yml --limit 10 --json databaseId,conclusion,headBranch | ansi strip | from json)
    let rows: list<record> = ($rows | where headBranch == $tag)
    if ($rows | is-empty) {
        error make {msg: $"no publish workflow run for ($tag) — was the release actually published?"}
    }
    {id: ($rows | first | get databaseId), conclusion: ($rows | first | get conclusion)}
}

# Waits for repo1 to SERVE the release's POMs before the consumers bump.
# curl's own retry IS the wait — one HEAD per attempt, the delay between
# them, the exit code the verdict; no sleep loop, no spin. The bump goes out
# only after this gate: a bump before the sync turns every consumer's CI red
# on 404/429 (measured on 5.7.0 and 5.8.0).
def wait-central [version: string]: nothing -> bool {
    let modules: list<string> = ["kap-core", "kap-stream"]
    let attempts: int = 90      # 90 × 20 s = 30 min of sync lag
    let delaySecs: int = 20
    let results: list<record> = ($modules | par-each {|module|
        let url: string = $"https://repo1.maven.org/maven2/io/github/damian-rafael-lattenero/($module)/($version)/($module)-($version).pom"
        let res: record = (curl -sf -o /dev/null --retry $attempts --retry-delay $delaySecs --retry-all-errors --max-time 30 -I $url | complete)
        {module: $module, ok: ($res.exit_code == 0)}
    })
    let missing: list<string> = ($results | where {|r| not $r.ok } | get module)
    if ($missing | is-empty) {
        true
    } else {
        log 'central' $"still not served by repo1: ($missing | str join ', ')"
        false
    }
}

def bump-repo [repo: string, from_v: string, to_v: string]: nothing -> string {
    let dir: string = $"($REPO_ROOT)/($repo)"
    let cat: string = $"($dir)/gradle/libs.versions.toml"
    if not ($cat | path exists) {
        return $"($repo) :: REFUSED — no version catalog at ($cat)"
    }
    let dirty: string = (git -C $dir status --porcelain -- gradle/libs.versions.toml | complete | get stdout | str trim)
    if ($dirty | is-not-empty) {
        return $"($repo) :: REFUSED — the catalog has uncommitted changes"
    }
    let pin = (open --raw $cat | lines | where {|line| $line =~ '^kap = '})
    if ($pin | is-empty) {
        return $"($repo) :: REFUSED — no 'kap =' pin in the catalog"
    }
    if ($pin | first | str contains $"\"($to_v)\"") {
        return $"($repo) :: ALREADY at ($to_v)"
    }
    let branch: string = (git -C $dir branch --show-current | complete | get stdout | str trim)
    if $branch != 'master' {
        return $"($repo) :: REFUSED — on branch '($branch)', not master"
    }
    let pulled: record = (git -C $dir pull --ff-only origin master | complete)
    if $pulled.exit_code != 0 {
        return $"($repo) :: REFUSED — pull --ff-only failed: ($pulled.stderr | str trim)"
    }
    let pattern: string = $"^kap = \"($from_v)\""
    # pure nu: BSD sed takes the s/// SCRIPT, not the pattern (the old
    # `sed -i '' $pattern ...` died with "invalid command code ^")
    let new_pin: string = $"kap = \"($to_v)\""
    let updated: list<string> = (open --raw $cat | lines | each {|line|
        if ($line =~ $pattern) { $new_pin } else { $line }
    })
    (($updated | str join "\n") + "\n") | save --force $cat
    let after = (open --raw $cat | lines | where {|line| $line =~ '^kap = '} | first)
    if not ($after | str contains $to_v) {
        return $"($repo) :: FAILED — the pin did not land: ($after)"
    }
    git -C $dir add gradle/libs.versions.toml
    # prose parens inside $"…" are CODE — the interpolation evaluates them
    # ("build(deps)" once tried to run a command named deps)
    let msg: string = ('build(deps): kap ' + $from_v + ' → ' + $to_v)
    let committed: record = (git -C $dir commit -m $msg | complete)
    if $committed.exit_code != 0 {
        return $"($repo) :: FAILED — commit: ($committed.stderr | str trim)"
    }
    let pushed: record = (git -C $dir push | complete)
    if $pushed.exit_code != 0 {
        return $"($repo) :: FAILED — push: ($pushed.stderr | str trim)"
    }
    $"($repo) :: BUMPED ($from_v) → ($to_v) — committed and pushed"
}

def main [
    --to: string = $DEFAULT_TO          # the released kap version
    --from: string = $DEFAULT_FROM      # the pin the consumers currently carry
    --repos: string = $DEFAULT_REPOS    # comma-separated consumer repos
]: nothing -> nothing {
    # The Ghostty tab runs a bare nu-nightly: no interactive PATH. The brew
    # bin carries gh and git; sed and curl are system-wide either way.
    $env.PATH = ($env.PATH | prepend '/opt/homebrew/bin')
    let repo_list: list<string> = ($repos | split row ',' | str trim)

    # ── Phase 1: kap CI on master ────────────────────────────────────────
    let ci = (latest-ci-run)
    if $ci.conclusion == 'success' {
        log 'ci' $"run ($ci.id) already green"
    } else {
        log 'ci' $"watching run ($ci.id) — conclusion: ($ci.conclusion | default 'running')"
        let ok = (watch-run $ci.id 'ci')
        if not $ok {
            error make {msg: $"CI run ($ci.id) FAILED — not tagging a red master"}
        }
        log 'ci' $"run ($ci.id) green"
    }

    # ── Phase 2: the GitHub release (the publish workflow's trigger) ─────
    let tag = $"v($to)"
    ensure-release $tag

    # ── Phase 3: the publish workflow ────────────────────────────────────
    let pub = (latest-publish-run $tag)
    if $pub.conclusion == 'success' {
        log 'publish' $"run ($pub.id) already green"
    } else {
        log 'publish' $"watching run ($pub.id) — conclusion: ($pub.conclusion | default 'running')"
        let ok = (watch-run $pub.id 'publish')
        if not $ok {
            error make {msg: $"publish run ($pub.id) FAILED — the consumers stay on ($from)"}
        }
        log 'publish' $"run ($pub.id) green — ($to) is uploading to Central"
    }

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
    let results: list<string> = ($repo_list | each {|repo| bump-repo $repo $from $to })
    $results | each {|line| log 'consumers' $line } | ignore

    let failed = ($results | where {|line| ($line | str contains 'REFUSED') or ($line | str contains 'FAILED') })
    if ($failed | is-not-empty) {
        error make {msg: $"($failed | length) consumer(s) did not bump — see the lines above"}
    }
    log 'done' $"all consumers on kap ($to)"
}
