# verify-claims.nu — the numeric-claim guard. Unit: the line counter, the
# floor arithmetic and the two expectation predicates over temp files. E2E:
# the real script in this worktree (read-only: it only globs and opens), which
# must still verify the repository's own claims.
# kind: unit
# kind: e2e
use std/assert
use ../verify-claims.nu [count-lines-with test-floor expect-contains expect-not-contains]

export type PathText = string
export type Paths = list<PathText>
export type Count = int
export type Flag = bool
export type ExitCode = int
export type OutputText = string
export type RunResult = record<exit_code: ExitCode, stdout: OutputText, stderr: OutputText>

const HERE: PathText = (path self)
const SCRIPT: PathText = ($HERE | path dirname | path dirname | path join 'verify-claims.nu')

# ── unit: the counter and the floor ─────────────────────────────────────
let tmp: PathText = (mktemp -d)
let a: PathText = ($tmp | path join 'a.kt')
let b: PathText = ($tmp | path join 'b.kt')
"one\n@Test alpha\n@Test beta\n" | save -f $a
"@Test gamma\ntwo\n" | save -f $b
let files: Paths = [$a $b]
assert equal (count-lines-with $files '@Test') 3
assert equal (count-lines-with $files '@Benchmark') 0
assert equal (count-lines-with [] '@Test') 0 "the empty family is the sum's zero"

assert equal (test-floor 0) 0
assert equal (test-floor 99) 0
assert equal (test-floor 100) 100
assert equal (test-floor 1099) 1000
assert equal (test-floor 1361) 1300

# ── unit: the expectation predicates ────────────────────────────────────
assert equal (expect-contains $a '@Test' 'kw') true
assert equal (expect-contains $a '@Benchmark' 'kw') false
assert equal (expect-contains ($tmp | path join 'absent.md') '@Test' 'kw') false
assert equal (expect-not-contains ($tmp | path join 'absent.md') '@Test' 'kw') true
assert equal (expect-not-contains $a '@Benchmark' 'kw') true
assert equal (expect-not-contains $a '@Test' 'kw') false
^rm -rf $tmp

# ── e2e: the repository's own claims, through the real script ───────────
let checked: RunResult = (^$nu.current-exe -n $SCRIPT | complete)
assert equal $checked.exit_code 0 $checked.stderr
assert ($checked.stdout | str contains 'Reality: ') $checked.stdout
assert ($checked.stdout | str contains 'All claims verified.') $checked.stdout

print 'verify-claims.nu ok — counter/floor/predicate unit, real-claim e2e'
