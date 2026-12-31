# Upgrade an existing app

An app created from the template has its own Git history. Keep shipping from your app repository. Use a separate local checkout of the template as a source for reviewing and integrating framework fixes.

Keep the version lineage in `config/template.toml`. `[template].original` identifies the release that created the app. `[template].framework` identifies the latest fully integrated framework release. Keep the app's original version and initialization date. Record the upstream commit hash alongside the framework version in your app's upgrade commit so the next upgrade can start from the same source.

## Preview and apply

Use a review branch in your app repository and commit existing work before starting. Obtain the two trusted upstream release commits in a separate local template checkout. Choose the old release that matches the app's recorded framework version and a newer release descended from it. Use the release notes and review the upstream diff. The commands below assume both release tags already exist locally. The script accepts tags or commit IDs and uses local Git objects.

```console
git -C ../native-template diff v0.1.0 v0.2.0
python3 ../native-template/scripts/template/upgrade.py --app . --upstream ../native-template --from v0.1.0 --to v0.2.0 --dry-run
```

Run the command from the app root. Running the script from the template checkout also works for apps created before the upgrade command existed. Preview is the default. It prints the resolved commit IDs, proposed file actions, and any paths that require manual integration. Use the printed commit IDs for the apply command to pin the reviewed inputs.

```console
python3 ../native-template/scripts/template/upgrade.py --app . --upstream ../native-template --from OLD_COMMIT --to NEW_COMMIT --apply
git diff
git status --short
python3 scripts/dev.py check
python3 scripts/dev.py build
```

Replace `OLD_COMMIT` and `NEW_COMMIT` with the printed hashes. Review existing and newly added files, then run the app's tests and build using its configured preset. Exercise the affected app flows on a device when the upgrade changes rendering, JNI, platform services, or lifecycle behavior. Commit the verified result to your app branch.

## What the command can apply

- The portable scope covers source and test files in the known Rust framework modules, Android renderer and platform modules, plus shared fixtures. An update or deletion requires an exact byte match with the old upstream file. An addition requires an unused path. Git symlinks, executable modes, and other unsupported file types in that scope require manual integration. Linked destination paths are rejected.
- The app's package, name, branding resources, generated features, demo choices, release versions, and module selections stay in the app. The command reports upstream samples and documentation outside the scope as preserved. An automatic upgrade edits only the framework version within the app manifest and preserves its formatting and other values.
- A change to a build input, toolchain, app host, JNI or wire contract, persistence schema, Android manifest or unrecognized path blocks applying the whole range and leaves the recorded version in place. These checks use file paths. Review the release notes and upstream diff for changes to existing public behavior before applying any range.

## Integrate a range that needs manual work

Use the preview's `manual` and `candidate` paths to locate the upstream changes. In the app review branch, bring over only the relevant framework changes and adapt the app's host code, dependencies or configuration where the release requires it. Keep the app crate reference in `rust/bridge/Cargo.toml` and the application ID and namespace in your own app configuration. For a locally edited framework path, compare the old upstream file, the new upstream file, and your app file to preserve the app's fixes. Reconcile both sides of wire changes with the shared fixtures and run the Rust, Kotlin, and Android checks. Follow the app's storage migration tests when upgrading persisted data.

Set `[template].framework` to the new release only after the complete integration is verified. For a selective backport, record the upstream commit in your app's commit message and keep the current framework version. The next upgrade may identify that backported file as a local edit to reconcile.

If an apply is interrupted, follow the [template transaction recovery steps](initialization.md#recovery). If a test fails after apply, your app branch still contains the full upgrade diff for review and changes can be compared with the previous app commit.
