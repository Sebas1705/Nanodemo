# AGENTS.md

nanodemo is an Android demo (Kotlin, Jetpack Compose, multi-module clean architecture, Hilt) that runs one chat on five AI engines with automatic fallback, plus a "Lab" of AI architecture and measurement experiments. The GitHub repo is public. Details: README.md, docs/AI_MODULES.md, docs/LAB.md, docs/DISTRIBUTION.md, docs/TELEMETRY.md.

## Layout
- `app/`: Application and MainActivity. `build-logic/convention/`: Gradle convention plugins (SDK levels, Hilt/KSP, Compose, detekt).
- `core/{common,ui,designsystem}`: telemetry facade, `AppTexts`, theme, shared composables.
- `domain/models` (contracts such as `InferenceBackend`), `domain/usescases/{inference,history}`.
- `data/`: one module per engine (`mlkitnano` A, `mediapipe` B, `cloudgemini` C, `litertlm` D, `firebaseai` E), plus `repositories`, `history` (Room), `embeddings`, `vision`, `firebasecore`, `analytics`, `crashlytics`.
- `feature/{chat,compare,config,device,stats,history,lab,main}`. Versions: `gradle/libs.versions.toml`.

## Commands
JDK 21 and an Android SDK (compileSdk 37, targetSdk 36, minSdk 31) are required; set `JAVA_HOME` and `ANDROID_HOME`. These come from the build files, README and CI; none was run while writing this file.
- What CI runs (`.github/workflows/ci.yml`, on PRs and pushes to main):
  `./gradlew :app:assembleDebug :app:assembleRelease testDebugUnitTest --continue "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8"`
- Debug APK: `./gradlew :app:assembleDebug`
- All JVM tests: `./gradlew testDebugUnitTest`; one module: `./gradlew :feature:lab:testDebugUnitTest`
- Release/R8 check: `./gradlew :app:assembleRelease` (signed with the debug key without `SIGNING_KEYSTORE_PATH`).
- Static analysis: `./gradlew detekt`. Not part of CI, and `ignoreFailures = true`, so read the output. CI runs no Android lint step.
- Install on a device: `./gradlew :app:installDebug`
- On Windows use `gradlew.bat` from PowerShell/cmd.

## Conventions
- Code, comments, docs, commits and PRs in English. Some existing comments and docs are Spanish; do not add more.
- UI strings: English in `values/`, Spanish in `values-es/`, same keys and format placeholders (parity tests exist in `feature:lab`). Text outside Compose (prompts, notices, data errors) goes in `AppTexts` (`core:common`).
- New modules apply the `buildlogic.android.*` convention plugins and are listed in `settings.gradle.kts`.
- `InferenceTier` names are persisted in history: the enum is append-only.
- Disable unsupported tier controls through `TierCapabilities`; do not hide them.
- Lab pipeline steps go through `runStep`, never straight to a backend. Pure logic needs JVM tests. Experiments register in `ExperimentRegistry`.
- Telemetry goes through the `Telemetry` facade. Never put prompts, responses, image paths or URIs in events, keys or logs sent to Firebase.
- Pipeline and device claims: say what was verified and where. Tiers D and E have not been run on a real device (README).
- Shell scripts and `gradlew` stay LF.

## Secrets
- Keys are optional at build time: environment variable, then `local.properties`, then empty (tier shows unavailable). The owner keeps them in Doppler (`nanodemo`, configs `dev`/`prd`).
- Never print, copy or commit `local.properties`, `*.jks`, `google-services.json`, tokens or keys. Use synthetic keys in test fixtures.
- Keys are compiled into the APK (`BuildConfig`). Never attach an APK to a GitHub Release, Actions artifact, issue or PR.
- A local build with real keys calls real services. To keep telemetry off, set `ANALYTICS_ENABLED=false` and `CRASHLYTICS_ENABLED=false` as environment variables.

## Do not
- Release by any route other than Firebase App Distribution through `.github/workflows/release-apk.yml`.
- Create or push `v*` tags, or run that workflow: both publish to testers. Owner only, and the commit must be on main.
- Commit, push, open or merge PRs unless the owner asked. No `--no-verify`, no force push to main, no commit trailers (`Co-Authored-By`, "Generated with").
- Add push-to-main distribution (removed on purpose), unpin the SHA-pinned actions or `firebase-tools` in the release path, or let `pull_request` runs use the self-hosted runner.
- Switch branches or discard changes you did not make: other sessions may share this working tree (there are also several worktrees).

## Owner-only
Doppler secrets and `DOPPLER_TOKEN`, signing keystore, Firebase/Google Cloud console (service account, tester group, AI Logic), API key restrictions and rotation, tags and releases.
