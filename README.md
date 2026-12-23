# CORTEX//BOARD

A slim, cyber-themed, local-first notes + lists + kanban app for Android with a **baked-in Qwen brain** and an **MCP tool bus**. Think Obsidian/Notion, minus the bloat, plus an on-device agent that actually organizes your vault.

- **Brain**: Qwen3 (GGUF) running on-device via llama.cpp — no cloud, no API key, works offline.
- **Nervous system**: everything the brain can do is an MCP tool. The same tools are exposed to external agents over a local MCP bridge, and the brain can call tools on any remote MCP server you uplink.
- **Automation**: drop raw thoughts into ⚡ capture (or share text from any app) — the auto-organizer files them into folders, tags them, writes a one-line summary, links related notes and extracts tasks.

## Features

| Area | What you get |
|---|---|
| **VAULT** | Markdown notes, `[[wikilinks]]` with backlinks + outbound links, inline `#tags`, folders, pins, FTS4 full-text search, quick capture, share-to-capture |
| **TASKS** | Lists, priorities (`!0-3`), `@list` and due-date (`^today` `^fri` `^+3d` `^2027-01-05`) inline syntax with a live preview, overdue/today/upcoming filters, undo delete, overdue count on the tab, task ↔ note links, AI-extracted tasks |
| **BOARD** | Multiple kanban boards (TODO / DOING / DONE) |
| **BRAIN** | Agent chat grounded in your vault (auto-retrieval of relevant notes + open tasks), live MCP tool trace, quick actions (brief, plan today, board it, link notes, weekly), persistent history, tok/s stats |
| **EXEC** | Your desk for the C-suite run by [Frank](https://github.com/LoQiseaking69/Frank): decisions waiting for you with every seat's position, approve / reject / defer, your actions, slipping work, objectives and risks. Keeps an offline copy and files decisions and briefs in the vault |
| **GRAPH** | Obsidian-style wikilink graph — force layout, pinch-zoom, tap to open, coloured by folder |
| **NEURAL OPS** | Per-note: organize (folder, tags, summary, links, tasks, auto-title for captures), summarize, clean, expand, next steps, continue writing, questions |
| **SYS** | Model library (Qwen3 0.6B / 1.7B / 4B — download, switch, delete), warm-up at launch, retrieval toggle, import any `.gguf`, ctx/threads/temp, Qwen3 reasoning toggle, auto-organizer schedule, MCP bridge, remote MCP uplinks, vault export (Obsidian-compatible markdown zip) |

## Architecture

```
Compose UI ──▶ Store (SQLite + FTS4, zero codegen)
     │
     ├──▶ Agent (Qwen ChatML + Hermes <tool_call>) ──▶ McpHub ──┬─▶ VaultMcpServer (in-process, 15 tools)
     │                                                           └─▶ RemoteMcpClient (Streamable HTTP, JSON/SSE)
     ├──▶ Organizer (+ WorkManager periodic job)
     └──▶ McpBridgeServer (127.0.0.1, bearer token) ◀── external MCP clients

LlamaEngine ──JNI──▶ cortex_jni.cpp ──▶ llama.cpp (pinned b11549, CPU backends dlopen'd per-device)
```

Design choices for "slim + fast":
- No Room/KSP/Hilt/OkHttp — plain SQLite, `HttpURLConnection`, manual DI.
- KV-cache prefix reuse in native code: multi-step agent turns only re-decode the new tokens.
- `GGML_CPU_ALL_VARIANTS` + backend dlopen: one APK picks the best ARM kernels (dotprod/i8mm/SVE) at runtime.
- GGUF is stored uncompressed in the APK and extracted once to internal storage, then mmap'd.

## MCP

**Vault tools** (used by the brain, and served by the bridge): `search_notes`, `read_note`, `create_note`, `append_to_note`, `update_note`, `list_notes`, `vault_overview`, `get_backlinks`, `create_task`, `list_tasks`, `complete_task`, `create_card`, `move_card`, `list_board`, `daily_log`, `save_executive_brief`, `record_call_outcome`.

**Frank collaboration tools:** `save_executive_brief` persists a structured brief from any executive seat under `Executive/Briefs`, including evidence, risks, next actions, lifecycle status, and whether approval is still required. `record_call_outcome` appends a Vapi/Frank outcome to a referenced note, or creates an `Executive/Calls` note when only `cortexboard_task_id` is available; it preserves explicit decisions, uncertainty, and the `requires_confirmation` boundary. These tools store context only; they do not authorize calls, financial actions, public posts, or other irreversible actions.

**C-suite desk** (EXEC): add your Frank server as an uplink with your CEO token. Any uplink that offers `export_ledger` is treated as the ledger. The on-device brain can read briefs, decisions and actions from it, but is never given the approval tool; only the EXEC buttons can send your answer. With a read-only token the tab shows everything and offers no buttons.

**Bridge** (SYS → MCP BRIDGE): serves the vault at `http://127.0.0.1:8765/mcp` (Streamable HTTP, JSON responses). Loopback only, bearer token required (auto-generated, rotatable). Browser requests from any non-loopback `Origin` are refused (the transport spec's DNS-rebinding guard), and requests are bounded (64 headers, 4 MB body, `Content-Length` required). From a PC:

```bash
adb forward tcp:8765 tcp:8765
curl -s http://127.0.0.1:8765/mcp -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

**Uplinks** (SYS → MCP UPLINKS): one-tap presets fill in the address for Frank's C-suite server and for NOMAD OS (0.4.0 or later, on the same phone); you paste the token. Or add any Streamable-HTTP MCP server (HTTPS, or plain HTTP to `127.0.0.1`/`localhost` only; SYS says why a URL is refused). Its tools appear to the brain as `<server>__<tool>`; servers whose names collide get `_2`, `_3` suffixes. Uplink tools are offered to the brain only while their descriptions fit in half of its context window. Responses are capped at 4 MB, and an expired session is re-initialised and the call retried once.

## Build

CI does everything: `.github/workflows/android.yml` installs NDK 29 + CMake, clones llama.cpp at the pinned tag, downloads the GGUF, bakes it into `assets/models/model.gguf`, builds `assembleRelease` and uploads the APK as an artifact.

**Releasing:** bump `VERSION` on `main` (e.g. `0.1.0` → `0.2.0`). CI tags `v<version>` and publishes a GitHub Release with the APK attached. Pushing a `v*` tag manually works too.

- **Default model**: `Qwen/Qwen3-0.6B-GGUF` → `Qwen3-0.6B-Q8_0.gguf` (~640 MB APK). 
- **Other models**: Actions → *Build APK* → *Run workflow* → set `model_url` / `model_name` (e.g. a Qwen3-1.7B or 4B GGUF for stronger phones).
- **Lite APK**: run the workflow with `bundle_model: false`, then IMPORT GGUF in SYS.

### Release signing (recommended)

Without secrets the APK is signed with an ephemeral debug key, so each build needs a reinstall. To get upgradeable builds, create a key once and add four repo secrets:

```bash
keytool -genkeypair -v -keystore cortex.jks -alias cortex -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 cortex.jks   # → KEYSTORE_BASE64
```

Secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` (`cortex`), `KEY_PASSWORD`.

### Local (no GitHub Actions needed)

The build scripts set up everything: JDK 17, Android SDK 36, build-tools 36.0.0, NDK 29 and CMake 3.31.6, llama.cpp at the pinned tag, and optionally the model. They run the unit tests, build the release APK and copy it with a SHA-256 to `dist/`.

Windows: double-click `build.cmd`, or from a terminal:
```bat
build.cmd -CheckOnly                   :: see what is installed and what would be downloaded
build.cmd -AcceptLicenses              :: lite APK (download or import the model in SYS)
build.cmd -AcceptLicenses -BundleModel :: bake Qwen3-0.6B into the APK (~640 MB)
```
Before building, the script checks free disk space (about 15 GB with the NDK), the folder path and Windows long-path support (keep the repo in a short path such as `C:\src\cortexboard`). Downloads are retried, Gradle output goes to `build-logs\`, the likely cause is shown if the build fails, and the APK path and SHA-256 are printed at the end. Without git, llama.cpp is downloaded as a zip. Licenses are only accepted with `-AcceptLicenses`. The Windows script has not yet been run on a Windows machine; if it stops, the first lines of the error say why.

macOS / Linux:
```bash
./build.sh --accept-licenses
./build.sh --accept-licenses --bundle-model --model-url <GGUF url> --model-name Qwen3-1.7B-Q8_0
```

Other options: `-CheckOnly`/`--check` (report only), `-Install`/`--install` (adb install on a USB phone), `-Clean`/`--clean`, `-SkipTests`/`--skip-tests`. Without the `CB_KEYSTORE_*` variables the APK is signed with your local debug key.

### Tests

`./gradlew testDebugUnitTest` runs JVM unit tests for the tool-call parser, ChatML formatting, MCP result/JSON-RPC/schema helpers, the bridge's HTTP parsing and origin guard, uplink URL rules, server-name namespacing, wikilink/tag parsing, and, against real SQLite and Compose on the JVM, the store, database upgrade, vault tools, export and the EXEC desk. The build scripts run them before every build.

## Requirements

Android 9+ (API 28), arm64-v8a, ~1.5 GB free storage for the default model. 6 GB+ RAM recommended for 1.7B+ models.
