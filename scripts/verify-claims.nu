#!/Users/lattenero/.local/bin/nu-nightly
# Verifies that the numeric claims in README.md, LAWS.md and docs/ match the
# actual repository contents. Runs as a CI job — fails the build on drift.
#
# Usage: ./scripts/verify-claims.nu
#
# Migrated from verify-claims.sh on 2026-11-02. Counts are pure pipelines;
# the expectation helpers return bool so the caller threads `failed`.

export type ModuleName = string
export type ModuleNames = list<ModuleName>
export type FilePath = string
export type FilePaths = list<FilePath>
export type Needle = string
export type Desc = string
export type Count = int
export type Flag = bool
export type RepoPath = string

export const LIB_MODULES: ModuleNames = [
    "kap-core"
    "kap-arrow"
    "kap-resilience"
    "kap-stream"
    "kap-fs"
    "kap-ktor"
    "kap-kotest"
    "kap-micrometer"
    "kap-ksp"
    "benchmarks"
]

# How many lines in [files] carry [needle]; 0 over an empty family (the
# sum's empty element, so the caller never special-cases a missing glob).
export def count-lines-with [files: FilePaths, needle: Needle]: nothing -> Count {
    if ($files | is-empty) { return 0 }
    ($files
        | each {|f| open --raw $f | lines | where {|l| $l | str contains $needle } | length }
        | math sum)
}

# The documented floor: the test count rounded DOWN to the hundred.
export def test-floor [count: Count]: nothing -> Count {
    (((($count / 100) | math floor) | into int) * 100)
}

export def expect-contains [file: FilePath, substring: Needle, desc: Desc]: nothing -> Flag {
    if not (($file | path exists)) {
        print $"FAIL ($desc) — missing ($file)"
        return false
    }
    if (open --raw $file | str contains $substring) {
        print $"OK   ($desc) \(($file)\)"
        true
    } else {
        print $"FAIL ($desc) — expected '($substring)' in ($file)"
        false
    }
}

export def expect-not-contains [file: FilePath, substring: Needle, desc: Desc]: nothing -> Flag {
    if not (($file | path exists)) {
        print $"OK   ($desc) \(($file) absent\)"
        return true
    }
    if (open --raw $file | str contains $substring) {
        print $"FAIL ($desc) — stale '($substring)' still in ($file)"
        false
    } else {
        print $"OK   ($desc) \(($file)\)"
        true
    }
}

def main []: nothing -> nothing {
    let repo: RepoPath = ($env.FILE_PWD | path dirname)
    cd $repo

    let kotlin_files: FilePaths = ($LIB_MODULES | each {|m| glob $"($m)/**/*.kt" } | flatten)
    let test_files: FilePaths = ($LIB_MODULES | each {|m| glob $"($m)/**/*Test.kt" } | flatten)
    let bench_files: FilePaths = (glob "benchmarks/**/*.kt")

    let test_count: Count = (count-lines-with $kotlin_files "@Test")
    let suite_count: Count = ($test_files | length)
    let bench_count: Count = (count-lines-with $bench_files "@Benchmark")
    let floor: Count = (test-floor $test_count)

    print $"Reality: ($test_count) @Test · ($suite_count) suites · ($bench_count) @Benchmark"
    print ""

    mut failed: Flag = false

    # ── Exact counts ────────────────────────────────────────────────────
    if not (expect-contains "LAWS.md" $"**($test_count) tests across ($suite_count) suites" "LAWS.md test/suite count") {
        $failed = true
    }

    # README: exact benchmark count, floor for test count
    if not (expect-contains "README.md" $"($bench_count) JMH benchmarks" "README benchmark count") {
        $failed = true
    }
    if not (expect-contains "README.md" $"($floor)+ tests" "README test-count floor") {
        $failed = true
    }

    # Living docs must not carry stale benchmark counts
    for file in ["docs/comparison.md" "docs/index.md"] {
        if not (expect-contains $file $"**($bench_count) JMH benchmarks**" $"benchmark count in ($file)") {
            $failed = true
        }
    }

    # ── Stale-claim tripwires (any old number reappearing) ──────────────
    for file in ["README.md" "docs/comparison.md" "docs/index.md"] {
        if not (expect-not-contains $file "119 JMH" $"($file) stale 119") {
            $failed = true
        }
    }

    print ""
    if $failed {
        print "CLAIM DRIFT DETECTED — update the claims \(or the code\) and re-run."
        exit 1
    }
    print "All claims verified."
}
