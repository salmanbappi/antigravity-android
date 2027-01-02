# Antigravity Hybrid Kotlin + Compose Experiment

Experimental standalone module (`com.agy.hybrid`) testing native Kotlin + Jetpack Compose UI for the daily hot paths (sidebar, streaming chat feed, composer, model/workspace pickers) against the local Go `language_server`, with a scoped WebView fallback for unported upstream screens.

This lives isolated under `hybrid/` on the `exp/kotlin-hybrid-ui` branch so the existing Gradle-free APK builder (`build.sh`, `app/`, `modules/builder/`) remains untouched.

## What Was Verified From Upstream (`web/main.js`)

Running `python3 hybrid/scripts/extract_rpcs.py` decodes all 104 embedded base64 `FileDescriptorProto` (`Bd("...")`) blobs from `web/main.js` with 0 errors:

- **19 services**, **729 RPC methods** (690 unary, 36 server-streaming, 3 client-streaming), **3,903 messages**
- Full machine-readable index: [rpc-inventory.json](docs/rpc-inventory.json)
- Human-readable index: [RPC_SURFACE.md](docs/RPC_SURFACE.md)

The vertical slice in this prototype uses these verified `exa.language_server_pb.LanguageServerService` RPCs:

| Feature | RPC | Kind |
|---|---|---|
| Sidebar conversations | `GetAllCascadeTrajectories` | `unary` |
| Workspaces | `GetWorkspaceInfos` | `unary` |
| Models | `GetCascadeModelConfigData` | `unary` |
| New conversation | `StartCascade` | `unary` |
| Send prompt | `SendUserCascadeMessage` | `unary` |
| Stop active run | `CancelCascadeInvocation` | `unary` |
| Live step stream | `StreamAgentStateUpdates` | `server_streaming` (`application/connect+json`) |

## Layout

- `scripts/extract_rpcs.py`: Zero-dependency protobuf descriptor decoder for `web/main.js`.
- `app/src/main/java/com/agy/hybrid/core/CoreConfig.kt`: Loopback host/port (`45157` release / `45158` dev), CSRF token, and SHA-256 cert pin config (supports Intent extras `core_port`, `csrf_token`, `core_cert_sha256`).
- `app/src/main/java/com/agy/hybrid/data/ConnectEnvelope.kt`: Pure 5-byte Connect streaming frame codec (unit-tested in `ConnectEnvelopeTest.kt`).
- `app/src/main/java/com/agy/hybrid/data/ConnectClient.kt`: OkHttp TLS-pinned ConnectRPC JSON client (unary + `Flow` server streaming).
- `app/src/main/java/com/agy/hybrid/data/Models.kt`: DTOs and JSON parsers matching decoded `gemini_coder.Step` and summary fields (unit-tested in `ModelsTest.kt`).
- `app/src/main/java/com/agy/hybrid/data/AntigravityRepository.kt`: Typed repository over `LanguageServerService`.
- `app/src/main/java/com/agy/hybrid/ui/theme/AgyTheme.kt`: Colors mirrored from `web/jetbox.css` and `web/index.html`.
- `app/src/main/java/com/agy/hybrid/ui/HybridViewModel.kt`: `StateFlow` state holder with stream reconnect/cancellation.
- `app/src/main/java/com/agy/hybrid/ui/HybridApp.kt`: Compose drawer, chat feed, thinking toggle, tool chips, composer, and connection dialog.
- `app/src/main/java/com/agy/hybrid/ui/WebFallbackSheet.kt`: Scoped loopback WebView sharing core origin, CSRF token, and TLS pin.

## Build & Test

This environment runs on Android ARM64 without `javac`/`gradle`. The experimental CI workflow `.github/workflows/build-hybrid-experiment.yml` runs unit tests and builds `hybrid/app/build/outputs/apk/debug/app-debug.apk` on `ubuntu-latest` when triggered manually or pushed to `exp/kotlin-hybrid-ui`.

Locally with Android SDK + Gradle 8.10.2+:

```bash
cd hybrid
gradle :app:testDebugUnitTest :app:assembleDebug
```

## Integration Path With Main App

Once the prototype is validated on device against a running `language_server`, replace `CoreConfig` with values passed directly from `com.agy.core.CoreServerService` and `CoreReadyProbe.matchesCert(...)`, and add direct Kotlin calls to existing `com.agy.*` handlers (OAuth, notifications, clipboard, folder picker, wake locks).
