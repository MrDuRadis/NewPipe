# Offline WEB SABR integration

OpenAI Codex generated this experiment for the two personal forks. It has no upstream approval.

Check out the Android fork and the extractor fork in sibling directories named
`NewPipe` and `NewPipeExtractor`. The tested extractor revision is
`7429614e381d248c3b6276fd11feeefd9763c410`, based on AudricV's stream API refactor.
With JDK 21, the JDK 17 toolchain and Android SDK 37 available, run this from `NewPipe`.

```sh
./gradlew -p sabr-integration testDebugUnitTest
```

This separate Gradle build compiles the application's SABR sources directly with
the refactored extractor. It leaves the main application's dependency graph unchanged.
The extractor fetches synthetic player responses and the adapter consumes the selected
audio format from that session. An injected HTTP client returns two synthetic UMP
responses. Any unexpected request fails the test. Gradle needs dependency access
on the first build. The media tests never contact YouTube.

The test checks byte delivery only. The bytes are synthetic and are not playable media.
It does not establish that a live session will work, that a player can seek or that
a download can be resumed. Do not include real tokens or signed URLs in fixtures.
