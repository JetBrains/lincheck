# gedoor/legado — github:gedoor/legado@9bb0569269ed557753fc3866250970de6d454fcf (no JVM code at this commit)

The brief pins upstream sources at commit `9bb0569269ed557753fc3866250970de6d454fcf` on the default branch `main`.
A sparse clone made on 2026-12-12 got that commit as `HEAD`, so the branch has not moved since the brief.
The commit contains no source code, and the repository has no other branch, tag or release.
So nothing was compiled or run. 0 of the 18 `hunt-*` calls were used: no fetch, no `hunt-javac`, no compile, no run.
JDK: not applicable (17 by default).

## Scope
What the repository holds on 2026-12-12 (git over HTTPS and `gh api -X GET`, read-only):

- **Branches**: `main` only (`git ls-remote --heads`, `gh api repos/gedoor/legado/branches`), at the pinned commit.
- **History**: one commit, `9bb0569269ed557753fc3866250970de6d454fcf`, 2026-05-27 16:30:57 +0800, message `公告`
  ("Announcement"). GitHub reports `pushed_at` 2026-05-27T08:41:54Z, a size of 52 KB and no license (`license: null`).
- **Files at the pinned commit** (`git ls-tree -r HEAD`, full checkout after `sparse-checkout disable`):
  `README.md` and `公告链接.png` ("announcement link"). That is the whole tree.
  `upstream-files.txt` is empty: no `.java`, `.kt`, `.kts`, `.scala`, `.clj` or `.groovy` file.
- **Tags and releases**: none (`git ls-remote --tags`, `gh api …/tags`, `gh api …/releases` all empty).
- **Maven**: no published artifact found. The brief describes Legado as an Android book reader that is not published
  as a library, and `https://repo1.maven.org/maven2/io/legado/` returns 404.
- **Why it is empty**: `README.md` is a legal notice. It says that the project involved infringement, that the author
  has borne the legal consequences, and that the project's content is therefore deleted. It asks everyone to stop
  all infringement-related activity, and it links to the IP-protection notice of China Literature (阅文).
- **Survey**: the grep of `GUIDE-RUN3.md` §2 over the checkout matches no file (exit status 1). There is no JVM file
  for it to search.

Where the pre-deletion code still exists. It was not used:

- The repository still serves 1729 `refs/pull/N/head` refs and 8 `refs/pull/N/merge` refs (`git ls-remote`).
  The newest of them, `refs/pull/5804/head`, points at `c1ba0073784aafb3abf241e7e9d11953011a458f` (2026-05-20,
  one week before the deletion). The 5637 forks also keep the code. The pull-request API returns 404,
  and issues are disabled (`has_issues: false`).
- These refs and forks are other people's branches, not the project's, and the brief pins the empty commit.
  The owner removed the code on purpose, under a legal notice. Bringing it back into the hunt and its published
  report is a call for the lead, not for a testing agent. So no class was read from them.
  If the lead wants the last pre-deletion code tested, the starting point is the first parent of a recent merge
  ref, or the base of a recent pull request. For example, the base of `refs/pull/5324/merge` (2025-12-07) is
  `083cb297b7a8638367ca91011a85234b8419449c`. The base of the newest pull request (#5804) could not be read,
  because the pull-request API returns 404.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|

No rows: the pinned commit contains no class.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|

No test was written: there is nothing at the pinned commit to test.

## Findings
None.

## Tool gaps and limitations met
None. No checker was run.

## Notes
- The brief warned that the default branch may be nearly empty and said to check the other branches. There are no
  other branches: `main` is the only head ref. The rest of the remote refs are the pull-request refs listed above.
- `upstream/` was deleted after the inspection. The commit and the commands above are enough to repeat it.
  Two fetches of commit objects only (`--filter=tree:0`) were used to date the pull-request refs: the 8 merge refs at
  depth 2 and `refs/pull/5804/head` at depth 1. No tree or source file of those commits was downloaded.
- The Maven Central search API (`search.maven.org/solrsearch`) returned no JSON from this machine, so the Maven
  check rests on the 404 of the `io/legado` group path and on the brief.
