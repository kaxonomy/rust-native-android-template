# Architecture decisions

## 001 · One owner per session

A retained Android ViewModel schedules all JNI work on one serial worker. Rust keeps the session on that thread. No native pointers, global Activity references, callbacks into a destroyed window or locks across asynchronous calls are needed. The UI thread posts events and applies decoded batches. A recreated renderer requests a fresh mount. Rust supplies a bounded restoration snapshot for process death.

## 002 · Stable framework identity

The application package and crate are customizable. The renderer, platform package and native library keep fixed names and own the JNI binding. App renames therefore leave the ABI intact. Keep the package name of the bridge class through R8.

## 003 · One installable artifact

Gradle selects the ABI, profile and modules and asks Cargo to build sources. The wrapper and Cargo lock pin the build. A Kotlin app and the matching Rust library ship together, so a binary protocol mismatch is an error. Never interpret an incompatible payload as a valid update.

## 004 · Bounded request and reply

Use a copied byte array each way, with a versioned Postcard envelope. The sender retains no reference after the call. This avoids unsafe cross-language lifetimes and allows a JVM worker to decode an entire transaction before posting it. The main thread admits one transaction at a time. Only merge adjacent edits to the same field. An intervening click must observe the earlier edit.

Revision numbers order transactions within a mount. A renderer epoch separates Activity instances. A stale reply must never touch a new Activity. A failed patch requires a fresh mount, since later incremental patches depend on it.

## 005 · Native presentation belongs to Android

Rust defines what the user sees and which events are meaningful. Android handles per-frame motion, focus, IME composition and recycling. Persist only the bounded data needed to restore the user's task. Keep passwords, credentials, platform handles and view objects out of saved state.

## 006 · Opt in at the platform boundary

Use a typed request and ticketed result for a device service. A request must pass wire validation, host policy and the platform's permission check. Compile permission-bearing adapters and manifests together. The standard build requires no network, notification, camera or storage permission. Each app chooses which prompts and external actions it can initiate.

## 007 · Controlled inputs and native gestures

Keep the Android editor alive during patches. Acknowledge controlled values even when Rust rejects an edit, but leave newer edits and active IME composition alone. Native selection, press feedback and back progress stay local. Rust commits state, including tab histories and modal dismissal, once a gesture completes.

## 008 · Disk and task lifetimes

Use the app's private files directory and one SQLite connection on the serial worker. Keep small persistent preferences separate from versioned transient snapshots and from Keystore records. Validate schema ownership and migrate in a transaction before exposing the database. Recover by reopening failed reads or retrying a failed write. Never reset a damaged database automatically.

Presentation snapshots contain only bounded integers for scroll offsets, stable row keys and selection in ordinary fields. A password editor contributes no presentation record. If application code unwinds, discard its in-flight Rust session before the next mount. An app's optional diagnostic sink receives categories without user input or raw exception strings.

## 009 · Optional network and platform costs

Resolve a preset and individual build overrides once in Gradle settings. Forward Rust features to Cargo and select the corresponding Kotlin sources, manifest entries and dependencies. The full client uses Rustls with its supported AWS-LC provider and Mozilla roots. Explicit TLS configuration avoids relying on a separate Java initialization path for a platform verifier. Apps with private trust anchors or an enterprise trust policy must review that choice. The demo's network example decodes bundled data locally. The HTTP tests use a loopback server. No user account, token or external service is needed.

## 010 · Small, reviewable application changes

Use the template manifest for identity and pin the app crate through the bridge's package alias. Keep the Rust package name independent of the stable JNI class and native library name. The initializer asks Cargo to reconcile workspace entries and rejects external dependency changes. A versioned index identifies removable examples by path and content. Stage file changes and original contents in the same filesystem before writing.

Feature generators register a concrete serializable state field per route, with non-overlapping ranges of stable view IDs. App-level navigation can reach these routes from a demo or blank home. Generate reusable compositions in Rust. Extend the wire only when a new native capability is required.

## 011 · Exercise real native controls offline

Isolate the removable demo behind a single module. Keep a typed stack per tab and validate both the tab roots and the allowed child sequences before restoring a task. Parse the exact application scheme and authority in Android and a finite set of routes in Rust. Provide a typed document parameter and bounded Unicode-safe pages for license text.

Generate the 10,000 rows only when the list first opens. Share the immutable results between declarations and reconcile edits by stable key. A small native cache restores viewport anchors on navigation. Keep search terms and generated data out of the process snapshot. Performance diagnostics measure actual Rust filter work and compile only with debug assertions.

## 012 · Measure at each boundary

Isolate serialization and reconciliation in the host harness. Time JNI from the Android worker and trace startup and list interactions in a separately signed, optimized benchmark package. The first native hierarchy can arrive after the Activity starts, so report fully drawn on its first pre-draw. Keep emulator smoke runs separate from physical performance budgets.

Lock the runtime configurations that supply the packaged Android code. The optional image loader yields three dependency graphs, selected by effective modules after overrides. Use the same selection for packaging and lockfiles. Match the shipped Rust library to its debug symbols by ABI and GNU build ID. Keep the R8 map, bundle, APK and native symbols together with checksums.

## 013 · Update framework sources without taking ownership of app files

Compare two trusted upstream commits in a separate checkout. Apply a compatible framework fix only if each local file still matches its old upstream bytes. Keep the generated app's identity and original template version. A protocol, host, dependency or schema change requires explicit integration and verification. This keeps framework updates available to apps with independent Git histories.

## 014 · Separate verification, signing and publication

Ordinary checks and push builds use read-only repository permissions and no release credentials. Resolve dependencies from pinned inputs and check the packaged runtime notices against the repository. Exercise initialization in fresh checkouts only. Keep the same checks available to generated applications without trying to initialize them again.

Require a manual dispatch for signing. Only the requested publication job receives write access. Require an existing tag pointing to the verified commit, validate checksums after artifact transfer and leave the separate R8 map and debug archive out of the public asset list.
