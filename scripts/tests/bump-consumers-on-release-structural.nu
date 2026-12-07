# bump-consumers-on-release structural — the e2e leg for the kap release tail.
#
# The script creates a GitHub release, waits on repo1 and pushes commits into
# three real repos; it has no dry-run and its PATH prepend defeats a stub, so
# executing it in a test would publish. The owner's law for an effect-only
# edge is the structural proof (lib/structural.nu): it parses, its shebang
# interpreter resolves, and no stale pre-restructure import survives. The
# pure logic (classifier, gh-JSON row parsers) is the unit leg beside this.
#
# kind: e2e
# covers: /Users/lattenero/Projects/kap/scripts/bump-consumers-on-release.nu
use std/assert
use /Users/lattenero/Scripts/lib/structural.nu [findings, Findings]

export type ScriptPaths = list<string>
export type Flag = bool

let scripts: ScriptPaths = ['/Users/lattenero/Projects/kap/scripts/bump-consumers-on-release.nu']

let issues: Findings = (findings $scripts)
let clean: Flag = ($issues | is-empty)
assert $clean ($issues | each {|i| $"($i.path): ($i.reason) — ($i.detail)" } | str join (char nl))

print 'bump-consumers-on-release structural ok — the release tail parses and resolves; execution stays out of tests'
