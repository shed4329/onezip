# OneZip local GUI agent acceptance test

This is a project test specification, not a tool-specific skill. A human or an
agent with Windows desktop interaction and screenshot inspection can execute it.
It complements Maven/JUnit tests and is not a GitHub Actions workflow or AI code
review. Follow the executing environment's instructions for desktop access,
window capture, and approval.

## Scope and prerequisites

- Windows desktop session and JDK 21. The Maven Wrapper supplies Maven. The agent needs to inspect and
  interact with the actual OneZip window, including native file dialogs.
- Run against the current workspace and record its commit and uncommitted
  changes. Do not mistake an already running OneZip process for the test app.
- Use only a fresh directory under `target/gui-agent/` for fixtures, archives,
  extracted files, logs, screenshots, and isolated application settings. Never
  use personal archives or delete files outside the test directory.
- If desktop interaction, screenshots, a display, or a required dialog is not
  available, mark affected cases BLOCKED with the reason. Static source review,
  a process launch, or a screenshot alone does not prove a GUI action passed.
- Do not modify global file associations, install shell integration, or access
  unrelated windows. Do not silently change the user's desktop configuration.

## Prepare

1. Create the unique run directory first. In an isolated child shell, set
   `JAVA_TOOL_OPTIONS` to include `-Donezip.settings.dir` and
   `-Donezip.settings.legacy-dir`, both pointing to distinct directories inside
   that run directory. Set these overrides before running Maven, so test JVMs
   cannot migrate or modify the user's settings. Keep them for the GUI process;
   restore the prior environment when the child shell exits.
   Run `./mvnw.cmd test` and `./mvnw.cmd -DskipTests package` from the repository root. Record
   the result and identify the generated `target/onezip-*-all.jar`. If either
   command fails, report the failure; do not use an old build as the current one.
2. Create a unique run directory beneath `target/gui-agent/`. Create an input
   folder containing a UTF-8 text file with Chinese characters, a binary file,
   an empty file, and an empty subfolder. Record SHA-256 hashes of the files.
   Prepare separate empty archive and extraction output directories.
3. Start the freshly built GUI JAR with `java -jar`, passing the JVM properties
   `onezip.settings.dir` and `onezip.settings.legacy-dir` before `-jar`, both
   pointing to distinct directories inside the run directory. Record the process
   ID, the exact command and the JAR path. Capture the application's stdout and
   stderr inside the run directory. Resolve the matching window from the fresh
   process; do not assume a previously observed window handle is still valid.

## Cases

For every case, record steps, observed result, expected result, and PASS, FAIL,
or BLOCKED. Capture relevant window evidence where the environment permits it.

1. **Launch and navigation.** Verify the main window appears, its primary
   controls and labels are visible, and navigation to compression, extraction,
   settings, and back works. Check for clipped, overlapping, unreadable, or
   missing controls at the current display size and scaling. Record both.
2. **Compress.** Through the actual GUI, select the prepared input folder and
   create a ZIP in the test output directory. Verify the interface reports
   success and the archive exists. Record any layout or interaction issue.
3. **Browse and extract.** Open the newly created archive in the GUI, confirm
   the expected names appear, then extract to the separate test directory.
   Compare every extracted file's SHA-256 to the source and verify the empty
   folder exists. A success message alone is insufficient.
4. **Invalid input.** Open a deliberately invalid archive created within the
   test directory. Confirm the GUI reports a readable error and stays usable;
   confirm it did not change the valid archive or source fixtures.
5. **Settings.** Change a reversible appearance or language setting in the
   isolated instance, check the visible result, restart the test instance using
   the same isolated settings directory, and check whether the setting persists.
   Record the chosen setting and expected behavior. Do not change system settings.

If a case fails, preserve its evidence and continue only when the next case can
be run independently. Do not change the application to make the test pass while
recording the same run as a pass.

## Report and cleanup

Write a report in the run directory with date, OS, Java/Maven versions, commit,
dirty status, command and build result, display size/scaling, each case's
status, observations and evidence paths, and reproducible steps for failures.
Distinguish verified behavior from assumptions. Report incomplete coverage and
any unavailable tools. The final overall result is PASS only if every case
passed; otherwise list FAIL and BLOCKED separately.

Close only the process started for this run. Preserve the report and fixtures
for review. If the app cannot be closed normally, report it rather than
terminating unrelated processes. Never claim an agent has run this specification
merely because this document exists.
