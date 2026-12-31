# Third-party licenses

When the demo is present, its About screen reads [the offline inventory](inventory.txt). [Third-party notices](THIRD-PARTY-NOTICES.txt) contains the upstream attributions, license terms, and notices associated with those entries. Keep this file with release distributions.

The inventory covers dependency inputs for all template presets and module overrides across the three supported Android ABIs. Gradle supplies the external AARs and JARs resolved by `releaseRuntimeClasspath` when all modules are enabled. The generator reads their cached Maven POMs, including inherited license declarations, and extracts license and notice files from the archives and embedded JARs. Gradle platforms and variant redirects without resolved artifacts are omitted.

Rust entries come from the normal dependency closure of the bridge with storage, network and the demo feature (when present) enabled. Cargo resolves each Android target separately against `Cargo.lock`. The inventory includes native code bundled with dependencies, including SQLite and the license notices shipped with AWS-LC and ring. It excludes development and build-only dependencies and procedural macros. Actual packaged code varies with the selected preset, target, linking, and R8 shrinking.

## Refresh or verify

Set up the pinned toolchains and use Python 3.11 or newer. Cargo metadata and Gradle's artifact task use local dependency caches by default.

```sh
python3 scripts/build/notices.py
python3 scripts/build/notices.py --check
python3 -m unittest tests.test_notices
```

On a fresh checkout or a runner with a partially restored cache, use `--resolve`. Gradle can resolve a library from cached metadata even when its Maven POM is missing. The generator asks Gradle for the POM of each selected module and any missing parents needed for attribution. It uses the project's configured repositories and honors `Cargo.lock` and the app's Gradle release runtime dependency lock.

```sh
python3 scripts/build/notices.py --check --resolve
```

After a successful run, repeat with `--check` alone to verify the offline cache. If the generator reports conflicting POMs for one version, inspect the differing files and their sources before regenerating any notices.

On Windows, use `py -3` in place of `python3`.

The check compares both generated files byte for byte and rejects unreviewed declared license terms. Review changes to dependency licenses and bundled notices before updating the allowlist or Maven license mapping in [the generator](../../scripts/build/notices.py). For a customized app, review its release artifact and include notices for any dependencies, code, and assets added outside these dependency graphs.

## Supplemental upstream files

The Android Maven artifacts use [the Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt). The generator shares that text across matching copies and preserves upstream copyright statements. Some dependencies carry their own license variants and attribution, which appear in the notices.

The jni 0.22.5 and rustls-platform-verifier-android 0.2.0 crate archives omit license files. The shared Apache license and these exact upstream MIT texts cover those entries.

- [jni 0.22.5 MIT license](https://raw.githubusercontent.com/jni-rs/jni-rs/f396f5a9d21583e62df38d78bb66b705167bdde3/LICENSE-MIT)
- [rustls-platform-verifier-android 0.2.0 MIT license](https://raw.githubusercontent.com/rustls/rustls-platform-verifier/252e25161a91af476cbea620e29d277592d27ec7/LICENSE-MIT)
