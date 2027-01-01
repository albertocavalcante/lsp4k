# lsp4k

Idiomatic Kotlin Multiplatform library for the [Language Server Protocol (LSP)](https://microsoft.github.io/language-server-protocol/).

## Features

- **Pure Kotlin** - No Java dependencies, designed for Kotlin from the ground up
- **Multiplatform** - JVM, JS (Node.js and browser) and Kotlin/Native targets; see [Targets](#targets) for which ones CI runs
- **kotlinx-serialization** - Type-safe JSON serialization with `@Serializable` data classes
- **Coroutines** - Async-first API with `suspend` functions and `Flow`
- **DSL-based** - Intuitive builder DSL for server configuration
- **JSON-RPC transport integration** - Uses `jsonrpc4k` for LSP message framing and transports

## Modules

| Module | Description |
|--------|-------------|
| `lsp4k-protocol` | LSP type definitions (`Position`, `Range`, `Diagnostic`, etc.) |
| `lsp4k-server` | Server-side abstractions and DSL |
| `lsp4k-client` | Client-side abstractions (for testing, editors) |
| `example` | Example language server application |

## Quick Start

```kotlin
val config = languageServer {
    serverInfo("my-server", "1.0.0")

    capabilities {
        textDocumentSync = TextDocumentSyncKind.Incremental
        completionProvider = CompletionOptions(triggerCharacters = listOf(".", ":"))
        hoverProvider = true
    }

    onInitialized {
        client.window.logMessage(MessageType.Info, "ready")
    }

    textDocument {
        didOpen { params ->
            client.textDocument.publishDiagnostics(
                PublishDiagnosticsParams(uri = params.textDocument.uri, diagnostics = emptyList()),
            )
        }

        completion { params ->
            CompletionResult.ListResult(
                CompletionList(
                    isIncomplete = false,
                    items = listOf(CompletionItem(label = "hello", kind = CompletionItemKind.Text)),
                ),
            )
        }

        hover { params ->
            Hover(HoverContents.Markup(MarkupContent(kind = MarkupKind.Markdown, value = "**Hello** from lsp4k!")))
        }
    }
}

fun main() {
    val exitCode = runBlocking {
        val server = config.start(TransportFactory.stdio())
        server.awaitTermination()
        server.exitCode ?: 1 // 0 when the client sent shutdown before exit
    }
    exitProcess(exitCode)
}
```

## Specification, targets and transports

### Specification version

lsp4k implements [LSP 3.18](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/),
including its proposed (still unfinalized) items such as inline completion, text document content and
`rangesFormatting`. Proposed items follow the published meta model and can change when the specification does.

Conformance is checked against the vendored LSP 3.18 `metaModel.json` during `./gradlew check`:
`MetaModelConformanceTest` (`lsp4k-protocol`) verifies every structure, enumeration, type alias, request and
notification against its lsp4k serializer with an empty ratcheting allow-list, and `MethodCoverageTest`
(`lsp4k-server`) checks that every method has the server and client hooks or calls required by its direction.
See [Specification conformance](#specification-conformance) below for details.

### Targets

| Target | What CI does |
|--------|--------------|
| JVM (toolchain 17, published for Java 17) | Runs all tests, including the loopback TCP (`TcpEndToEndTest`, `MultiClientTcpEndToEndTest`) and child-process stdio (`StdioProcessEndToEndTest`) end-to-end session tests, on Linux, plus Linux ARM64 and Windows ARM64 runners; a separate job builds a Java 17 consumer |
| JS (Node.js, browser) | `./gradlew check` on Linux runs browser and Node.js tests for `lsp4k-server` and `lsp4k-client` (`lsp4k-protocol` disables `jsBrowserTest` and is covered by Node.js); Node.js tests also run on the Linux ARM64 and Windows ARM64 jobs |
| macOS native (`macosArm64`, `macosX64`) | `./gradlew check` on a macOS runner with Apple targets enabled |
| `linuxX64` | Tests run on the Linux job |
| `linuxArm64` | Cross-linked on x64 Linux; the test executables run on a Linux ARM64 runner |
| `mingwX64` (Windows) | Tests run on a Windows x64 runner; the same executables run on a Windows ARM64 runner under x64 emulation |

The end-to-end session tests are JVM only.

#### Platform support

| Platform | JVM (17+) | Node.js | Kotlin/Native |
|---|---|---|---|
| Linux x64 | tested in CI | tested in CI | tested in CI (`linuxX64`) |
| Linux ARM64 | tested in CI | tested in CI | tested in CI (`linuxArm64`, cross-compiled on x64, run on an ARM64 runner) |
| macOS x64 | not tested in CI | not tested in CI | not tested in CI |
| macOS ARM64 | tested in CI | tested in CI | tested in CI (`macosArm64`) |
| Windows x64 | not tested in CI | not tested in CI | tested in CI (`mingwX64`) |
| Windows ARM64 | tested in CI | tested in CI | x64 emulation: Kotlin/Native has no Windows ARM64 target, so the `mingwX64` executables run under Windows 11 x64 emulation |

The Linux ARM64 and Windows ARM64 jobs run on GitHub-hosted ARM64 runners (`ubuntu-24.04-arm`, `windows-11-arm`).
Kotlin/Native has no Linux ARM64 host (KT-36871) and no Windows ARM64 target (KT-68504).

### Transports

lsp4k does not frame bytes itself; `start(transport)` takes a `jsonrpc4k` `Transport` and speaks `Content-Length`
framed JSON-RPC over it. jsonrpc4k provides stdio (`TransportFactory.stdio()`), TCP client and listener
(`TcpSocket`, `TcpListener`), Unix sockets, named pipes (Node.js on Windows), Node IPC, a child process
(`ProcessTransport`) and an in-memory pair (`InMemoryTransport.pair()`). Which of them each platform supports is
tabulated in the [jsonrpc4k README](https://github.com/albertocavalcante/jsonrpc4k#transports-by-platform); an
unsupported combination throws `UnsupportedTransportException`.

```kotlin
val listener = TcpListener.bind("127.0.0.1", 0)           // server process
val server = config.start(listener.accept())

val session = clientConfig.start(TcpSocket.connect("127.0.0.1", port)) // client process
```

## Server API

`lsp4k-server` has a handler hook for every client-to-server request and notification of LSP 3.18 and a
typed call for every server-to-client one.

| Handler block | Methods |
|---------------|---------|
| `textDocument { }` | `didOpen`, `didChange`, `didClose`, `didSave`, `willSave`, `willSaveWaitUntil`, `completion`, `completionResolve`, `hover`, `signatureHelp`, `declaration`, `definition`, `typeDefinition`, `implementation`, `references`, `documentHighlight`, `documentSymbol` |
| `editing { }` | `codeAction`, `codeActionResolve`, `codeLens`, `codeLensResolve`, `documentLink`, `documentLinkResolve`, `documentColor`, `colorPresentation`, `formatting`, `rangeFormatting`, `rangesFormatting`, `onTypeFormatting`, `rename`, `prepareRename`, `foldingRange`, `selectionRange`, `linkedEditingRange` |
| `insights { }` | `semanticTokensFull`, `semanticTokensFullDelta`, `semanticTokensRange`, `inlayHint`, `inlayHintResolve`, `diagnostic`, `moniker`, `inlineValue`, `inlineCompletion` |
| `hierarchy { }` | `prepareCallHierarchy`, `callHierarchyIncomingCalls`, `callHierarchyOutgoingCalls`, `prepareTypeHierarchy`, `typeHierarchySupertypes`, `typeHierarchySubtypes` |
| `workspace { }` | `symbol`, `workspaceSymbolResolve`, `executeCommand`, `workspaceDiagnostic`, `textDocumentContent`, `didChangeConfiguration`, `didChangeWatchedFiles`, `didChangeWorkspaceFolders`, `willCreateFiles`, `didCreateFiles`, `willRenameFiles`, `didRenameFiles`, `willDeleteFiles`, `didDeleteFiles` |
| `notebook { }` | `didOpen`, `didChange`, `didSave`, `didClose` |
| `window { }` | `workDoneProgressCancel` |
| top level | `onInitialize`, `onInitialized`, `onShutdown`, `onExit`, `onSetTrace`, `onProgress`, `onRequest`, `onNotification`, `onRequestError`, `onNotificationError`, `onMessage`, `interceptRequest`, `interceptNotification` |

Handlers run with a `HandlerContext` receiver exposing `client` and `server`. Request handlers receive a
`RequestContext` that also exposes `requestId`, `method`, and `workDoneProgress`, and handlers of requests
that support partial results receive a `PartialResultContext` with `sendPartialResult`:

```kotlin
textDocument {
    references { params ->
        workDoneProgress?.begin("Searching references")
        for (chunk in findReferences(params)) {
            if (!sendPartialResult(chunk)) return@references findAllReferences(params)
        }
        emptyList() // the final result is empty once partial results were sent
    }
}
```

In `capabilities { ... }`, `ServerCapabilitiesBuilder` exposes every `ServerCapabilities` property directly
(including boolean/kind shorthands and options properties) and provides `provide*(*Options)` /
`provide*(*RegistrationOptions)` helpers for every union-typed capability (for example
`provideTextDocumentSync`, `provideCodeAction`, `provideRename`, `provideHover`, and
`provideInlineCompletion`); explicit `provide*` calls take precedence over shorthand/options properties
regardless of declaration order:

```kotlin
capabilities {
    provideTextDocumentSync(
        TextDocumentSyncOptions(
            openClose = true,
            change = TextDocumentSyncKind.Incremental,
            willSave = true,
            save = Either.right(SaveOptions(includeText = true)),
        ),
    )
    provideCodeAction(CodeActionOptions(codeActionKinds = listOf(CodeActionKind.QUICK_FIX), resolveProvider = true))
    provideRename(RenameOptions(prepareProvider = true))
    provideHover(HoverOptions(workDoneProgress = true))
    provideInlineCompletion(InlineCompletionOptions(workDoneProgress = true))
}
```

Calls to the client are grouped the same way: `client.window` (`showMessage`, `showMessageRequest`,
`logMessage`, `showDocument`, `createWorkDoneProgress`), `client.workspace` (`applyEdit`, `configuration`,
`workspaceFolders`, every refresh request), `client.textDocument.publishDiagnostics`, `client.registration`
(`registerCapability`, `unregisterCapability`, and a `register` helper returning a handle that unregisters),
plus `telemetryEvent`, `logTrace` (filtered by the trace level from `initialize` and `$/setTrace`), `progress`
and `cancelRequest`. For custom server-to-client extension methods outside the standard namespaces, use
`client.notify(...)` and `client.request(...)`, which provide both raw `JsonElement?` and typed `KSerializer`
overloads.

```kotlin
appScope.launch {
    val progress = server.client.window.createWorkDoneProgress()
    progress.begin("Indexing", cancellable = true)
    for ((index, file) in files.withIndex()) {
        if (progress.isCancelled) break
        index(file)
        progress.report(percentage = index * 100 / files.size)
    }
    progress.end()
}
```

Inbound messages are dispatched concurrently with bounded limits (jsonrpc4k `BoundedDispatchPolicy`; the
default allows 16 running request handlers and 1024 queued messages, with a 5 second drain timeout). Pass
`policy = ...`, `inboundLimits = ...` (`InboundResourceLimits`), and `outboundLimits = ...`
(`OutboundResourceLimits`) to `start` to configure dispatch, framed input, and framed output limits;
`BoundedDispatchPolicy(1, 1024)` runs one request at a time. The same holds for `languageClient {}.start(...)`.

- Requests run concurrently. A request that arrives while the queue is full is answered with a server busy error.
- Notifications are barriers: every earlier request finishes before a notification runs, and later messages
  wait for it. `didOpen`, `didChange` and `didClose` therefore run in wire order, and a request sees the effect
  of every notification sent before it.
- `$/cancelRequest` cancels the handler of the request it names, which is answered with `RequestCancelled`
  (-32800). Cancelling a request to the client, or letting it time out, sends `$/cancelRequest` to the peer.
- A handler may await client requests such as `client.workspace.configuration`: responses are read outside the
  dispatch queue. A chain of nested waits can still use up the concurrency limit.
- Control notifications skip the barrier: they run as soon as they arrive, in wire order among themselves and
  beside the running request handlers, so their handlers can run concurrently with request handlers. The
  server's set, `SERVER_CONTROL_NOTIFICATIONS`, holds `window/workDoneProgress/cancel`, so a running request
  handler sees `workDoneProgress.isCancelled` flip and `awaitCancelled()` return while it works. The client's
  set, `CLIENT_CONTROL_NOTIFICATIONS`, holds `$/progress`, `window/logMessage`, `window/showMessage`,
  `textDocument/publishDiagnostics`, `telemetry/event` and `$/logTrace`, so a `window/showMessageRequest`
  handler waiting for the user does not hold them back. `start` adds the set to any policy it is given; list
  further methods in `BoundedDispatchPolicy.controlNotifications` to add them. Every other notification,
  including `didOpen`, `didChange` and `didClose`, stays a barrier.
- When the transport's input ends, the session stops admitting messages, lets the requests and notifications
  already admitted finish, writes their responses and then ends, so a peer that closes its output right after
  its last request still receives the response. `BoundedDispatchPolicy.drainTimeout` bounds the wait; requests
  still running then are cancelled and answered with `RequestCancelled`. Queuing those errors and writing the
  queued frames are each bounded by the larger of the drain timeout and one second, so a transport whose
  send blocks cannot keep the session alive; the whole drain takes at most the drain timeout plus twice the
  larger of the drain timeout and one second. On the client this also delays failing its pending requests to the
  server and `awaitTermination` by up to that bound after the server's output ends; pass a shorter drain timeout
  to shorten it. A zero drain timeout cancels the running handlers at once, still queues their
  `RequestCancelled` errors and writes the queued responses within those one-second bounds.

The server enforces the lifecycle: requests before `initialize` fail with `ServerNotInitialized`, a second
`initialize` and every request after `shutdown` fail with `InvalidRequest`, notifications other than `exit`
are dropped in those states, and `exit` records `exitCode` (0 after `shutdown`, otherwise 1) for the
application to act on.

### Error hooks, wire observers, and interceptors

`languageServer` exposes error hooks, raw wire observers, and coroutine interceptors:

```kotlin
val config = languageServer {
    onRequestError { method, id, error ->
        logger.error("Request $method ($id) failed", error)
        when (error) {
            is IllegalArgumentException -> ResponseError(ResponseError.INVALID_PARAMS, error.message ?: "Invalid params")
            else -> null // falls back to -32603 Internal Error without leaking details
        }
    }

    onNotificationError { method, error ->
        logger.warn("Notification $method failed", error)
    }

    onMessage { direction, message ->
        traceWire(direction, message)
    }

    interceptRequest { method, params, proceed ->
        withContext(CoroutineName("lsp:$method:$requestId")) {
            proceed(params)
        }
    }

    interceptNotification { method, params, proceed ->
        withContext(CoroutineName("lsp:$method")) {
            proceed(params)
        }
    }
}
```

- **Error hooks**: `onRequestError` maps uncaught non-`JsonRpcException`, non-`CancellationException`
  request handler failures to a `ResponseError`; returning `null` (or throwing from the hook) falls back to
  a generic `-32603` Internal Error without leaking internal details. `onNotificationError` receives
  uncaught notification handler exceptions.
- **Wire observers**: `onMessage` is repeatable on both `languageServer` and `languageClient`, observes
  decoded inbound and sent outbound `Message`s in wire order, isolates non-cancellation exceptions per
  observer so later observers still run, and carries zero overhead when unregistered (`ConnectionHooks.None`).
- **Interceptors**: `interceptRequest` (receiver `RequestContext`) and `interceptNotification` (receiver
  `HandlerContext`) are repeatable on `languageServer`, pre-compose once at server setup in outermost-first
  (onion) order with zero wrapper overhead when empty, propagate coroutine context via `withContext`, and
  run after lifecycle gating. Accepted `initialize` and `shutdown` requests are wrapped; `exit` bypasses
  notification interceptors so termination cannot be blocked (and `$/cancelRequest` is handled by
  `jsonrpc4k` before server dispatch).

### Tracking open documents

`TextDocuments` keeps the text of open documents in sync, including incremental edits in the
negotiated position encoding (UTF-16, UTF-8 or UTF-32). All operations are `suspend` and guarded by an
internal mutex, so concurrently dispatched notifications are safe. Changes whose version is not newer
than the tracked one are dropped and reported as `ChangeResult.STALE_VERSION`.

```kotlin
// Use the encoding your initialize result advertises (InitializeResult.capabilities.positionEncoding);
// UTF-16 is the protocol default when none is negotiated.
val negotiated: PositionEncodingKind? = initializeResult.capabilities.positionEncoding
val documents = TextDocuments(negotiated ?: PositionEncodingKind.UTF16)

languageServer {
    textDocument {
        didOpen { documents.didOpen(it) }
        didChange { documents.didChange(it) }
        didClose { documents.didClose(it) }
    }
}

val doc = documents.get(uri) // suspend; returns an immutable snapshot
val offset = doc?.offsetAt(Position(line = 3, character = 5))
```

For document span and cursor calculations in `lsp4k-protocol`, `Range` provides geometry operators and
helpers: `position in range` (half-open `[start, end)`), `containsInclusive(position)` (closed
`[start, end]`), `inner in outer` (full containment), closed-endpoint `intersects(other)` and
`overlap(other)`, enclosing `union(other)`, and `isValid()` (`start <= end`, with inverted ranges rejected
consistently by containment, `intersects`, and `overlap`).

### Position encoding negotiation

Positions count UTF-16 code units unless the client and server agree on `utf-8` or `utf-32`. A client lists
the encodings it supports in `general.positionEncodings`; the server answers with `positionEncoding`. Use
`negotiatePositionEncoding` for the decision: the first entry of the server's preference that the client
offers wins, and UTF-16 is the result when the client lists nothing or nothing matches.

```kotlin
negotiatePositionEncoding(listOf(PositionEncodingKind.UTF16, PositionEncodingKind.UTF8), listOf(UTF8, UTF16)) // UTF8
negotiatePositionEncoding(null, listOf(UTF8, UTF16)) // UTF16: the client offered nothing
```

The builder wires it into the default `initialize` result, and the outcome is `server.positionEncoding` once
`initialize` was answered, so `TextDocuments` can be created in the `initialized` hook:

```kotlin
val documents = CompletableDeferred<TextDocuments>()

languageServer {
    negotiatePositionEncoding(listOf(PositionEncodingKind.UTF8, PositionEncodingKind.UTF16))
    onInitialized { documents.complete(TextDocuments(server.positionEncoding)) }
    textDocument { didOpen { documents.await().didOpen(it) } }
}
```

A server that builds its own result in `onInitialize` calls `params.negotiatePositionEncoding(preference)` and
passes the value to `TextDocuments(encoding)`; `TextDocuments(params, preference)` and
`TextDocuments(serverCapabilities)` are shorthands for the same.

## Client

`lsp4k-client` covers every LSP 3.18 method in both directions. Calls to the server are grouped by
namespace on `session.server`; handlers for server requests and notifications are registered by
namespace in the `languageClient` DSL. For custom client-to-server extension methods, `session.server.notify(...)`
and `session.server.request(...)` provide both raw `JsonElement?` and typed `KSerializer` overloads (alongside
`onRequest` and `onNotification` in the `languageClient` DSL for custom server-to-client methods).
`languageClient { ... }` also supports `onRequestError`, `onNotificationError`, and repeatable `onMessage`
wire observers with the same error-fallback and observer-isolation semantics as `languageServer`. Like
server sessions, `config.start(transport, ...)` accepts `policy = ...`, `inboundLimits = ...`, and
`outboundLimits = ...`.

```kotlin
val config = languageClient {
    clientInfo("my-editor", "1.0.0")

    window {
        showMessage { params -> println(params.message) }
        showMessageRequest { params -> params.actions?.firstOrNull() }
        workDoneProgressCreate { params -> /* subscribe with session.progress.workDone(params.token) */ }
    }
    workspace {
        applyEdit { ApplyWorkspaceEditResult(applied = true) }
        configuration { params -> params.items.map { JsonNull } }
        semanticTokensRefresh { /* re-request tokens */ }
    }
    textDocument { publishDiagnostics { params -> render(params.uri, params.diagnostics) } }
}

val session = config.start(transport)
session.initialize()
session.server.textDocument.didOpen(DidOpenTextDocumentParams(item))
val hover = session.server.textDocument.hover(HoverParams(document, position))
val tokens = session.server.insights.semanticTokensFull(SemanticTokensParams(document))
session.shutdown()
```

Progress arrives as flows keyed by token (`session.progress`, backed by `ProgressStreams`). Per-token
streams (`values`, `partialResults`, `workDone`) buffer early notifications that arrive before the first
subscriber attaches (up to `BUFFER_CAPACITY`, 1024 values per token, across at most `MAX_BUFFERED_TOKENS`,
256 FIFO-evicted unsubscribed tokens) and replay them in wire order before live updates. Even with early
buffering, subscribing before sending the request that carries the token avoids buffer overflow or eviction:

```kotlin
val locations = async(start = CoroutineStart.UNDISPATCHED) {
    session.progress.partialResults<List<Location>>(token).toList()
}
session.server.textDocument.references(ReferenceParams(document, position, context, partialResultToken = token))
```

## Installation

Nothing is published yet, so build from source. Clone `lsp4k` next to a `jsonrpc4k` checkout (the build uses
the sibling `../jsonrpc4k` automatically). Then either include lsp4k in your build as a composite build, in
your `settings.gradle.kts`:

```kotlin
includeBuild("../lsp4k")
```

```kotlin
dependencies {
    implementation("io.lsp4k:lsp4k-server") // resolved from the included build
}
```

or publish to your local Maven repository with `./gradlew publishToMavenLocal`, add `mavenLocal()` to your
repositories and depend on `io.lsp4k:lsp4k-server:0.1.0-SNAPSHOT`. No remote repository serves these artifacts.

## Building

```sh
./gradlew check
```

On macOS, Apple native targets are enabled when a full Xcode is selectable by
`xcrun xcodebuild -version`. If Xcode is installed outside `/Applications`,
select it with `xcode-select` or launch Gradle with `DEVELOPER_DIR`:

```sh
DEVELOPER_DIR=/path/to/Xcode.app/Contents/Developer ./gradlew check
```

Use `-Plsp4k.enableAppleTargets=true` in CI when Apple native targets must be
present; the build fails during configuration if Xcode is not available.

`lsp4k-server` and `lsp4k-client` depend on `jsonrpc4k`, and the `lsp4k-protocol` JVM tests use it to
check the wire `Json` configuration. Local development uses
a sibling `../jsonrpc4k` checkout automatically when present. Use
`-Plsp4k.jsonrpc4kBuild=/path/to/jsonrpc4k` to point at another checkout, or
`-Plsp4k.useLocalJsonrpc4k=false` to force resolution from published artifacts.
For GitHub Packages, provide `gpr.user`/`gpr.key` Gradle properties or
`GITHUB_ACTOR`/`GITHUB_TOKEN` environment variables.

#### jsonrpc4k pin

`gradle.properties` records the jsonrpc4k revision lsp4k is validated against as `lsp4k.jsonrpc4kPin` (a full
40-character commit SHA). CI reads the revision from that file when it checks out jsonrpc4k, so the pin lives in one
place. When the build includes a jsonrpc4k checkout, `settings.gradle.kts` compares that checkout's git `HEAD` with the
pin: the build fails when `CI=true` and prints a warning locally. To build against another jsonrpc4k revision, pass
`-Plsp4k.allowJsonrpc4kPinMismatch=true`. To move the pin, change `lsp4k.jsonrpc4kPin` and check out that revision in
your sibling jsonrpc4k.

### Specification conformance

`check` runs two JVM tests against the LSP 3.18 meta model vendored, and pinned by SHA-256, at
`lsp4k-protocol/src/jvmTest/resources/lsp/3.18/metaModel.json`:

- `MetaModelConformanceTest` (`lsp4k-protocol`) maps every structure, enumeration, type alias, request and
  notification to its lsp4k serializer through an explicit table, then checks JSON property names, optionality,
  nullability, enumeration values, method directions and wire round trips under the production `Json`
  configuration. Known gaps belong in `conformance-allowlist.txt` next to the meta model (currently empty);
  the test fails for a violation that is not listed and for a listed one that no longer occurs.
- `MethodCoverageTest` (`lsp4k-server`) checks that every method has a server hook and a client call, or a server
  call and a client hook, as its direction requires.

## License

Apache License 2.0
