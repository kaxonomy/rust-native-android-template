# Architecture

A single Android application ships Kotlin code and a matching Rust library. Rust owns the user's task. Android owns the window, native controls and services. To change a feature, start in [the app crate](rust/app/src/lib.rs). Most changes stop there.

```mermaid
flowchart LR
    subgraph main[Android main thread]
        A[Activity and native Views]
        S[Session queue and frame checks]
        P[Platform policy and adapters]
    end
    subgraph worker[One serial worker per ViewModel]
        W[Kotlin codec and JNI]
        R[Rust session]
        F[App state and typed routes]
        U[Theme and keyed reconciliation]
        D[(Optional SQLite)]
    end
    A -->|events| S
    S -->|one request| W
    W <-->|Postcard| R
    R -->|actions| F
    F -->|declaration and effects| U
    U -->|patch| R
    F <--> D
    W -->|decoded frame| S
    S -->|apply| A
    A -->|service ticket| P
    P -->|typed result| S
```

## Ownership and dependencies

| Directory | Responsibility |
| --- | --- |
| [rust/app](rust/app/src/lib.rs) | Application composition, data validation, reducers, route mapping, presentation declarations and snapshot schema. The [feature registry](rust/app/src/features/mod.rs) binds generated screens to state and Home. |
| [rust/state](rust/state/src/lib.rs) | Generic typed navigation with bounded tab stacks and a modal. Apps define route types, parameters and valid histories. A blank app can use the simpler generated feature routes alone. |
| [rust/design-system](rust/design-system/src/lib.rs) | Semantic colors, dimensions, typography, accessibility preferences and theme resolution. |
| [rust/ui](rust/ui/src/lib.rs) | Portable nodes, events, operations, constraints and reconciliation. Depends on design and service contracts. |
| [rust/platform](rust/platform/src/lib.rs) | Typed service messages, outcomes and a mock for host tests. |
| [rust/storage](rust/storage/README.md) · [rust/network](rust/network/README.md) | Optional repositories and cancellable asynchronous HTTP. Neither crate depends on Android. |
| [rust/bridge](rust/bridge/src/lib.rs) | JNI entry points, protocol checks, session ownership, dispatch and encoding. Imports the app under the stable Cargo name `application`. |
| [android/app](android/app) | Activity lifecycle, insets, startup surface, platform policy and build integration. |
| [android/renderer](android/renderer) | Retained session, wire codec, native View bindings, input reconciliation, presentation restoration and disposal. |
| [android/platform](android/platform) | Android APIs, prompt lifetimes, permission checks, secure storage and service results. |
| [android/macrobenchmark](android/macrobenchmark) | Separately installed AndroidX tests for an optimized target. |

The build reads [application identity and preferences](config/template.toml) and [preset defaults](config/defaults.toml) in Gradle settings. The Android app selects platform source sets, dependencies, manifests and matching Cargo features. Gradle invokes cargo-ndk for the selected ABIs, tracks native inputs and packages `libnative_bridge.so`. Renaming the application leaves the JNI class and native library unchanged. See [modules](docs/development/modules.md) and [decisions](docs/architecture/decisions.md).

## From tap to pixels

1. A native listener supplies an event with a stable positive ID. Scrolling, touch feedback, IME composition and predictive back progress stay local. A completed back action goes to Rust when `canGoBack` is set.
2. [Session](android/renderer/src/main/kotlin/dev/rustnative/renderer/Session.kt) serializes requests. With one in flight, it buffers up to 256 events and merges adjacent edits of the same field or consecutive foreground updates. It preserves intervening actions. A batch carries at most 64 events and must fit its byte limit.
3. The worker encodes the request, calls JNI and decodes the reply. Rust checks the protocol, epoch, revision and serial. It checks targets against the mounted declaration. The active reducer must still validate actions against **current** state because an earlier event in a batch can change screens or invalidate a later action.
4. `App::update` returns whether a new declaration is needed. A dirty batch builds the active screen once. The session compares it to the previous tree and adds control acknowledgments, theme changes and explicit effects. A rejected edit can require a value acknowledgment even when state is unchanged.
5. Main checks the reply against its request, stores the accepted snapshot and applies the frame only to the matching attachment. The next request waits for this callback to return. The callback never waits for Rust.

### Identity and native rendering

[Reconciliation](rust/ui/src/reconcile.rs) validates the next tree and indexes nodes by ID. A stable ID and kind retain the View, including moves across parents. Removed children detach before disposal. New nodes are configured before insertion. Changed properties, text, labels, visibility and style generate targeted operations. The root is replaced on mount or a root ID change. Keep IDs stable across updates and use a different ID for a different logical control.

A virtual list carries keyed **data**, separate from the ordinary node count. Immutable rows may share an `Arc` between declarations. Changed ranges become row splices. [RecyclerView](android/renderer/src/main/kotlin/dev/rustnative/renderer/VirtualList.kt) binds visible items and recycles holders. A large update still pays for list data, validation, serialization and adapter work. Limit the data window for larger collections. See [component contracts](docs/components/README.md) and [measurements](docs/performance/README.md).

[NativeViews](android/renderer/src/main/kotlin/dev/rustnative/renderer/NativeViews.kt) owns the View registry. Programmatic changes guard listeners against feedback. Editors protect newer pending input and composition. The renderer releases removed listeners, windows, adapters, animations and image requests. A declarative tree contains no Android references.

## Memory, lifetime and recovery

- The ViewModel owns one executor. The Rust session lives in that thread's local storage and owns the app, last successful tree, environment, theme, sequence numbers and reusable reply buffer. No borrowed JNI array, native pointer or Activity crosses a call boundary. JNI copies bounded bytes into owned buffers and returns a JVM array. Unwinding stays contained inside the binding. A panic drops the in-progress session.
- A new Activity attaches with a fresh epoch and environment. Previously accepted input can drain before the new mount. Old replies cannot mutate the new window. Detach releases callbacks. Clearing the ViewModel queues native close on the same worker before executor shutdown.
- For process restoration the host saves the latest accepted Rust snapshot and a separate bounded presentation record for scroll and selection. In-flight edits can be lost. `App::restore` checks version, complete decoding and route validity. An incompatible transient snapshot starts a fresh task. SQLite uses an independent migration path. Never put passwords, service handles, full datasets or credentials in either snapshot.
- A stale protocol response or sequence mismatch allows one remount. A rendering exception, overload or failed recovery stops rendering and exposes retry or close. There is no rollback of already executed external work. Use application-level idempotency when retrying writes. [Protocol v1](docs/architecture/protocol.md) specifies byte order, tags, limits and compatibility tests.
- The Activity handles accepted initial links once and routes later Intents as events. Treat links as untrusted navigation input. Rust owns destination selection, accepted parameters, nested history and modal dismissal. Validate restored route sequences in the app in addition to the generic navigation bounds.

## Side effects

Small preference reads and writes run on the serial worker. A slow operation there also delays later input. Keep expensive tasks off that worker and off Android main. The optional HTTP crate provides async methods, explicit cancellation, bounded deadlines and local fixtures. An application adding live I/O owns its Tokio task lifetime, how completion wakes the session and how stale results are discarded. The starter starts no polling service or permanent network runtime.

For device work, issue a typed request with an outstanding ticket, authorize the capability in the host and handle every [platform outcome](docs/development/platform.md). Service completion re-enters the same event queue. Treat Activity teardown as cancellation and never assume an external operation was reversed. Use [testing and debugging](docs/development/testing.md) to verify a new boundary on both host and device.
