# Create an application

Choose **Use this template → Create a new repository** on GitHub. Clone the new repository and complete the [environment setup](environment.md). Keep your original checkout or commit any local work first. Initialization does not change Git history, remotes, signing keys, the license or original attribution.

Run the interactive command in the project root.

```console
python scripts/template/init.py
```

For repeatable setup provide all three identity fields. Previewing runs the same configuration and Cargo validation without editing your project.

```console
python scripts/template/init.py --name "My App" --package "com.example.myapp" --author "Your Name" --dry-run
python scripts/template/init.py --name "My App" --package "com.example.myapp" --author "Your Name"
python scripts/dev.py check
python scripts/dev.py run
```

- Choose a permanent, unique lowercase application ID. A new ID installed on a device has separate app data. Debug adds `.debug` and benchmarks add `.benchmark`.
- The project slug defaults to lowercase words from the display name. For a non-Latin display name the last package segment is the fallback. Use `--project quiet-notes` to set it explicitly, including when the name would collide with another crate.
- Use `--preset minimal`, `--preset standard` or `--preset full` for the [initial modules](modules.md). Add `--remove-demo` to keep only the blank starter. These are independent choices.
- The script sets the project and author metadata, initialization date, label, names and version lineage in [the application manifest](../../config/template.toml). Gradle reads that manifest for application ID, namespace, versions, label resource and included modules. Cargo rewrites the workspace lock in a temporary directory. The script checks for changes to external packages before applying it. A first run may need to fetch the Cargo index.
- The app source and tests move to the new Kotlin package. Android library namespaces and the JNI library name remain stable. An initialized repository rejects a second initialization.
- Demo removal verifies the recorded demo files before deleting them. It preserves unrelated files. Review the diff, including the README, then commit the generated application to your own repository. Use [the feature generator](features.md) and [component generator](components.md) to extend it.

## Recovery

The scripts check for existing destinations, symlinks, concurrent edits and invalid names. They stage the new files and originals under `.template-transaction/` in the same checkout. Use a filesystem supporting regular files, hard links and local atomic renames. Ordinary failures trigger rollback. If a process was killed, confirm that no command is still active, preserve a copy of the transaction directory and run the recovery command.

```console
python scripts/template/recover.py --interrupted
```

Recovery restores recorded originals, removes newly installed files and leaves independently edited content untouched. A conflict stops recovery, preserving the originals and the plan. Compare the affected path to the numbered `.old` and `.new` files identified by its zero-based position in `plan.json`. Save your edits elsewhere and restore either recorded version before resuming recovery. If `complete` was written, recovery only finishes journal cleanup. Empty source directories may remain after a move or rollback. They carry no build inputs.

## Template maintenance

On the source repository, maintainers can enable **Settings → General → Template repository** or run `gh repo edit OWNER/REPO --template` with admin access. A repository created from the template has its own history. Updating the template does not change an existing app.

Review intentional changes to bundled examples, screenshots and demo tests. Run `python scripts/template/demo_files.py --write` and commit the reviewed file index with them. Verify it with `python scripts/template/demo_files.py`. Keep personal files out of the example directories.
