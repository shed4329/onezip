# Build and maintenance

Install JDK 21. From the repository root, use the Maven Wrapper:

```powershell
.\mvnw.cmd test
.\mvnw.cmd verify
.\mvnw.cmd package javadoc:javadoc
.\mvnw.cmd javafx:run
```

On Linux use `./mvnw`. The Maven build produces the modular JAR and an `-all.jar` for `java -jar`; do not place the latter on a JPMS module path. CI tests on Windows and Linux. The regular Maven suite excludes desktop GUI acceptance; see [local testing and review](../tests/DEVELOPMENT.md) and [GUI acceptance](../tests/GUI_AGENT_TEST.md).

The former distribution, installer, formatting and static verification scripts are not included in this repository. Do not assume this checkout can reproduce historical portable images or installers. Previously published binaries are available from [Releases](https://github.com/shed4329/onezip/releases). Review any package and its license notices before distribution.

The application consists of CLI and JavaFX front ends, archive and codec engines, settings, and localization. Archive format and security constraints are described in [Java engine](JAVA-ENGINE.md); command-line usage is in [CLI](CLI.md).
