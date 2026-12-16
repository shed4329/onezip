# OneZip

A Java 21 file archiver with a JavaFX interface and command-line support.

## Build and test

Install JDK 21, then run the Maven Wrapper (on Windows use `mvnw.cmd`):

```sh
./mvnw test
./mvnw verify
```

The Maven configuration uses `src/` for application code and resources and `tests/` for tests and their fixtures. Third-party notices are in `licenses/` and alongside the relevant code and fixtures.

### Local tests (Windows PowerShell)

Run the normal local suite from any directory:

```powershell
& 'path/to/OneZip/tests/run-local.ps1'
```

From the project root, `./tests/run-local.ps1` is enough. The script invokes the same Maven Wrapper and test suite as CI and returns a nonzero exit code on failure. Reports are written to `target/surefire-reports/`.

For a shorter feedback loop, select a test class or method with Maven Surefire syntax:

```powershell
./tests/run-local.ps1 -Test ArchiveEngineTest
./tests/run-local.ps1 -Test 'ArchiveEngineTest#methodName'
./tests/run-local.ps1 -Clean
./tests/run-local.ps1 -Offline
```

`-Clean` removes previous Maven build outputs before the suite; `-Offline` requires Maven and all needed dependencies to be cached. The flags can be combined with `-Test`. GUI smoke tests are excluded by the existing Maven configuration and are not covered by this command. GitHub Actions runs the same Maven tests on fresh Windows and Linux runners, then verifies the packaged CLI.

For local desktop acceptance by a human or a GUI-capable agent, see [the GUI agent test specification](GUI_AGENT_TEST.md). It uses isolated fixtures and settings and requires actual interaction with the application.

### Pull request and release reviews

Commits run CI but do not automatically request a CodeRabbit review. Before
merging a PR, request a review on its current head by commenting
`@coderabbitai review` (or `@coderabbitai full review`). If the PR changes after
the review, request another review before merging. Check that CodeRabbit
actually reviewed the current commit: a skipped or rate-limited check can count
as passing and does not prove that review occurred. Automatic approval is
enabled; it requires the latest commit to be reviewed and applicable findings
and checks to be resolved. A skipped review cannot be automatically approved.

For a major release, add the `major-release-review` label to a non-draft PR targeting `main`.
At 00:17 Asia/Taipei, GitHub Actions reviews the text changes from the latest
published release tag to the PR head with DeepSeek and posts a comment on the
PR. Binary contents are not reviewed. The workflow avoids reviewing the same
tag and head twice; interrupted or failed reviews also need manual intervention
before retrying to avoid duplicate charges. A new commit requires another review. The scheduled
workflow runs only after it is merged to the default branch, requires the
`DEEPSEEK_API_KEY` GitHub Actions secret, and may be delayed by GitHub. Failed,
oversized or stale reviews must be resolved before release. Reviews consume API
credits and send the release diff to DeepSeek. It groups changes by file and
whole diff hunk, then submits the full diff and findings for cross-file
synthesis; oversized diffs stop rather than being silently truncated. Per-review
estimated spending is limited to US$5 by conservative pre-request admission and
reported token usage. The estimate is not a provider-enforced hard cap: token
estimates, price changes, and failed or interrupted requests can make actual
charges different or unknown. Usage records are uploaded as an Actions artifact.
The price snapshot expires on 2027-01-15 and must then be checked and updated.
Release publication and the presence of a completed review are not automatically
enforced by this workflow.

If a review fails or publication times out, inspect the PR checkpoint and the
Actions logs and artifacts first. A complete report may already have been
published; check the report's release tag and head before deciding to retry.
Check DeepSeek billing as well: interrupted requests can have unknown charges,
and a retry starts a new budget. Resolve the original cause and ensure no prior
run is still active. Only when a retry is needed, edit the existing checkpoint
comment to remove its first-line marker (retain the remaining text for audit).
The next scheduled run can then retry if the PR, label and release are still
eligible. Do not remove the marker from a valid completed review.

See [releases](https://github.com/shed4329/onezip/releases) for packaged applications.
