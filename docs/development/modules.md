# Selecting optional modules

Set `preset` in [the application manifest](../../config/template.toml). Gradle resolves the profile in [the framework defaults](../../config/defaults.toml), then applies individual boolean overrides from `[modules]`, then command-line properties. The resolved choices control Cargo features, Android dependencies, manifest entries and the module list passed to Rust. App initialization records the chosen preset and template version in the same manifest.

| Preset | Included by default | Additional permissions |
| --- | --- | --- |
| `minimal` | Rust state, JNI, native controls, icons and the platform adapter | None |
| `standard` | Minimal plus SQLite and Coil for local images | None |
| `full` | Standard plus Rust HTTP, connectivity, remote images and deep links | INTERNET, ACCESS_NETWORK_STATE |

To add just the database to a minimal application, set `preset = "minimal"` and add `storage = true` under the existing `[modules]` header. Keep generated configuration, Gradle wrapper files and the Cargo lock in version control. For temporary experiments, run from the repository root.

```console
python scripts/dev.py build --preset minimal --abis x86_64
python scripts/dev.py build --preset full --abis arm64-v8a
```

For fine control run Gradle in `android/`. Use `gradlew.bat` in Windows Command Prompt.

```console
./gradlew :app:assembleDebug -Ppreset=standard -Pimages=false -Plinks=true
```

| Setting | Contract |
| --- | --- |
| `storage` | Links [native-storage](../../rust/storage/README.md). Open SQLite on a worker. The example keeps an ordinary, typed appearance preference and retries a failed read before allowing replacement. With storage disabled the current task can still use saved-instance state. |
| `network` | Links [native-network](../../rust/network/README.md) and builds the Android connectivity adapter. A validated connection is a hint. Handle request failures even when online. Never put a bearer token in a URL, shared cache, snapshot or log. |
| `images` | Adds Coil. Use `asset://images/name.webp` for a file under `android/app/src/main/assets/images/`. With `network` also enabled, Coil can load public HTTPS images. Keep private images in an app-owned loader with an appropriate policy. The template disables disk caching on these requests. Built-in vector icons work without Coil. |
| `links` | Registers a custom scheme equal to the installed application ID with host `open`. Validate action, scheme, host, path and parameters. Custom schemes confer no trust or authentication. |
| `notifications` | Compiles notification support and adds POST_NOTIFICATIONS. Also register a channel and enable the host policy. No preset asks for notification permission automatically. |

For cameras, files, secure storage, background jobs and other opt-in actions, follow the [platform guide](platform.md). Shipping an adapter never authorizes an operation by itself. Consumers explicitly provide a policy and handle denials.

Standalone Cargo builds of `native-bridge` expose `minimal`, `standard`, `full`, `storage`, `network` and (when present) `demo` features. Use `--no-default-features` first when testing a subset. The Cargo aliases describe Rust dependencies only. A workspace-wide test deliberately compiles all member crates, including disabled libraries. To inspect the dependencies of an actual minimal binary, run `cargo tree --locked -p native-bridge --no-default-features --features minimal`.
