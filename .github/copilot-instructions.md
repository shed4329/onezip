# OneZip review context

OneZip is a Java 21 Maven archive application. Application sources and resources
are in `src/`; JUnit tests and archive fixtures are in `tests/`.

When reviewing changes, prioritize concrete, actionable regressions:

- Prevent archive path traversal, unsafe links and overwriting unrelated files.
- Check corrupt or encrypted archives, password handling, checksum verification,
  and cleanup after failure or cancellation.
- Check concurrent worker lifecycle, ordering, shared mutable state and resource
  ownership in compression and extraction.
- Preserve interoperability with independent archive implementations and cover
  edge cases, Unicode paths and existing formats when behavior changes.
- For JavaFX changes, consider user-visible regressions and whether GUI behavior
  is actually tested; `mvn test` excludes `GuiSmokeTest`.
- Identify missing tests for meaningful behavioral changes. Cite relevant code
  locations and describe a reproducible failure rather than speculative style issues.
