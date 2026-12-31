# Contributing

Start with the [architecture](ARCHITECTURE.md) and [development setup](docs/development/environment.md). The template aims to keep ordinary app work inside a small Rust feature. A reusable change should work with a renamed app, without the demo, and without a private service.

1. Describe the user journey or reproducible failure. For sensitive reports, follow [Security](SECURITY.md).
2. Identify the owner. Prefer a [feature](docs/development/features.md) or [component composition](docs/development/components.md) for application behavior. Keep platform-specific behavior in native adapters. Explain new dependencies and their effect on permissions, size and optional modules.
3. Add a regression test at the boundary that failed. Include both codecs and shared fixtures for protocol changes. Test old data and rollback for migrations. Use an isolated checkout for initialization, generation or upgrade tests.
4. Run the relevant [checks](docs/development/testing.md). For cross-module changes run the commands below, then exercise the affected flows on Android. Use `python3` or `py -3` if your system requires it.

```console
python scripts/dev.py format
python scripts/dev.py check
python scripts/dev.py build
git diff --check
```

Keep diffs focused. Review formatting changes before staging. Follow the [maintenance guide](docs/development/maintenance.md) for demo ownership, dependency locks and attribution. Document changes to public contracts, migrations and release steps. Preserve [LICENSE](LICENSE) and [NOTICE](NOTICE).

In the pull request, include observable behavior, checks actually run, skips, device and build details, and limitations. For visible changes attach redacted screenshots from the running app. For performance claims include the workload, device and repeatable measurements. Never attach real user data, credentials, signing material or unredacted traces.
