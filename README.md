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

For local desktop acceptance by a human or a GUI-capable agent, see [the GUI agent test specification](tests/GUI_AGENT_TEST.md). It uses isolated fixtures and settings and requires actual interaction with the application.

See [releases](https://github.com/shed4329/onezip/releases) for packaged applications.
