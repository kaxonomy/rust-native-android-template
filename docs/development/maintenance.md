# Maintain the template

Keep reusable controls and execution boundaries in framework modules. Keep routes, state, branding and permissions in the application. A repository generated on GitHub has independent history. Publishing a new template commit never updates an installed app or a generated repository. For existing applications follow [the upgrade guide](upgrading.md).

## Version and compatibility

- The workspace and current framework start at **0.1.0**. Use semantic versions. Publish compatible fixes as patches. During 0.x, document incompatible changes in a new minor release. At 1.x and later, reserve breaking changes for a new major version.
- In the source template, record the version for new apps in `[template].original` and the framework baseline in `[template].framework`. Keep `initialized` empty. Each new app records its own UTC initialization date. The private Cargo workspace packages have separate version metadata. For a source-only patch, leave package versions and build inputs alone so the upgrade command can apply the range. When package versions or dependencies change, update [Cargo.toml](../../Cargo.toml), reconcile [Cargo.lock](../../Cargo.lock) with Cargo and document manual integration steps.
- In a generated app, preserve `original`, the date, identity, enabled modules and app-specific versions. Advance `framework` after integrating a complete compatible range. Record the exact source commit with your change. A tag is useful only after a maintainer creates and verifies it.
- The [JNI protocol](../architecture/protocol.md), app snapshot and [database](../../rust/storage/README.md) have independent versions. Document their compatibility and migration behavior in the [changelog](../../CHANGELOG.md). For an architectural change, add a short [decision record](../architecture/decisions.md) with the constraint, owner and tradeoff.

## Refresh dependencies

Review each proposed update for Android API compatibility, toolchain support, size, license and behavior. [Dependabot](../../.github/dependabot.yml) groups weekly Cargo, Gradle and GitHub Actions updates. It cannot establish that a new set of transitive versions is acceptable.

1. Update exact Rust pins in the [workspace](../../Cargo.toml) and [toolchain](../../rust-toolchain.toml) where needed. Use `cargo update -p PACKAGE --precise VERSION` for the selected package. Review the lock diff and run the affected feature combinations.
2. Keep the [Android catalog](../../android/gradle/libs.versions.toml), Kotlin support in AGP, JDK, Android platform, build tools, Gradle wrapper, NDK and cargo-ndk compatible. For a wrapper update, use Gradle's wrapper task with the published distribution checksum, update both scripts and the JAR, then verify the distribution and wrapper against [Gradle's published checksums](https://gradle.org/release-checksums/).
3. For Android dependency changes, run `python scripts/build/android_locks.py`. Review the app locks for images disabled, local images and remote images, the benchmark lock and any settings lock changes. `--check` checks graph coverage and expected image dependencies. Resolving the actual classpaths during builds also checks the locked versions.
4. Run `python scripts/build/notices.py --resolve` and review the [inventory and licenses](../licenses/README.md). Review any change to [the license policy](../../deny.toml). Keep complete notices with distributions.
5. Pin Actions to full upstream release commit hashes, verify their source and review permission and runner changes. For a separately downloaded tool, update its published digest too. Test workflow changes with actionlint and the affected jobs.

```console
python scripts/build/android_locks.py --check
python scripts/build/notices.py --check --resolve
cargo deny --workspace --all-features --locked check advisories licenses sources
python scripts/dev.py check
```

Use the cargo-deny version in [Dependency checks](../../.github/workflows/maintenance.yml). It requires access to the advisory database. After dependency downloads, `python scripts/build/notices.py --check` can verify the local inventory offline.

## Check a candidate

- Review `git status --short`, `git diff --check` and any changes to wrapper files, workflows and permissions. Preserve the README application guide marker. If demo sources, tests or screenshots changed intentionally, review the file list, run `python scripts/template/demo_files.py --write` and verify with `python scripts/template/demo_files.py`. Never enroll personal files in this removal list.
- In fresh copies, exercise [initialization](initialization.md) in dry-run and apply modes with distinct names and package paths. Keep and remove the demo, generate a feature and component, and build the renamed app plus test packages. Check the generated README and manifest. Exercise the upgrade preview with real old and new commits when publishing an update.
- Run [host and device tests](testing.md) and [release verification](release.md). Compare [performance](../performance/README.md) under matching conditions. Replace a baseline only after explaining the impact and reviewing the measurements.
- Check the GitHub results for [CI](../../.github/workflows/ci.yml), [Extended tests](../../.github/workflows/extended.yml), Dependency checks and Release. Push workflows target `main`. Update the branch filters if an app uses a different default. Only fresh templates run the CI rename matrix. Generated apps continue to build and test their own code.

Use **Settings → General → Template repository** on the public source repository. Template consumers should review repository visibility, Actions permissions, release policy and private reporting options in their own copy.
