# Security policy

## Report a problem privately

Use **Security → Report a vulnerability** on the affected repository if private vulnerability reporting is available. Otherwise contact its maintainer through a verified private channel. Avoid public issues, pull requests and logs containing sensitive details. If a private channel is unavailable, request one without describing the issue publicly.

Include the affected commit, framework version, preset, Android API level, ABI, impact and a minimal reproduction with synthetic data. Remove keys, tokens, personal information and raw device traces. If a credential has been disclosed, revoke or rotate it with its issuer. Deleting the file alone cannot remove prior exposure.

## Scope and updates

Reports should identify whether the affected code is in the reusable template, a generated application or an upstream dependency. Maintenance targets the current source on the default branch. Generated repositories have separate histories. Their maintainers must review and [integrate framework fixes](docs/development/upgrading.md) into each shipped app.

## Deployment checklist

- Review the merged manifest and [enabled modules](docs/development/modules.md). Grant the minimum [platform capabilities](docs/development/platform.md) required by each user action. Validate external links, content URIs and service outcomes. A custom URI scheme cannot authenticate a sender.
- Keep credentials in the Android Keystore-backed service. Ordinary SQLite data, caches, saved state, clipboard contents and logs are unsuitable for secrets. The template requests disabled backup and excludes app data in its extraction rules. Review device and enterprise backup behavior for the app's data.
- Use HTTPS. The optional Rust client uses Mozilla roots and does not inherit a custom Android trust configuration. Public caches and remote image URLs must contain public data only. Keep tokens and private query parameters out of diagnostics.
- Restrict signing and release dispatches to trusted code and operators. Protect tags, secrets, caches and build artifacts. The App Bundle includes symbol metadata and the R8 map. Review [release visibility](docs/development/release.md) before distributing it.
- Review [dependency and license checks](docs/development/maintenance.md), test migrations with representative synthetic data and verify a signed update before rollout. The starter has no mandatory backend, analytics or telemetry. Each app owns its access controls, privacy policy and retention rules.
