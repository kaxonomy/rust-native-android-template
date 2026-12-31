# Build, sign and publish

Decide which artifacts can be distributed before starting a release. Protect the upload key, use a trusted checkout, review module permissions and run [tests](testing.md) against the release configuration. Keep the permanent application ID and raise `version_code` in [config/template.toml](../../config/template.toml) for each store submission. `version` is the user-facing name. Both are independent of the framework version.

## Unsigned verification

Leave all four signing variables unset.

```console
python scripts/build/notices.py --check --resolve
python scripts/dev.py release
python scripts/release/verify.py
```

Gradle produces a release APK and Android App Bundle under `android/app/build/outputs/`. R8 shrinks code and resources. The Rust release profile keeps line tables, uses thin LTO and retains panic containment. The default targets are arm64-v8a, armeabi-v7a and x86_64. If you intentionally narrow the build or override the preset, pass matching `--abis` and `--preset` to both release and verification commands.

The verifier checks identity, versions, Android platform permissions, ABI and ELF metadata, 16 KiB alignment for 64-bit libraries, bundle DEX and native contents, matching R8 mapping and native symbol build IDs, and the expected signing state. It stages the following in `artifacts/release/`.

| Artifact | Purpose |
| --- | --- |
| `app-release-unsigned.apk` or `app-release.apk` | Direct distribution requires the signed APK |
| `app-release.aab` | Bundle for a store that generates device-specific APKs |
| `mapping.txt` · `native-debug-symbols.zip` | Matching R8 and native crash diagnostics |
| `LICENSE` · `NOTICE` · `THIRD-PARTY-NOTICES.txt` | Distribution terms and attribution |
| `SHA256SUMS` | SHA-256 of each staged file, written last |

Use `--output artifacts/another-build` to preserve an earlier build. A different existing distribution is never replaced. On Linux run `sha256sum --check SHA256SUMS` inside the staged folder. On macOS use `shasum -a 256 -c SHA256SUMS`. On Windows compare `Get-FileHash -Algorithm SHA256` results to the manifest. Verify the manifest itself came from a trusted source.

## Sign locally

Use Android Studio's **Generate Signed Bundle / APK** wizard or the [Android signing guide](https://developer.android.com/studio/publish/app-signing) to create an upload key outside the repository. Store its backup and passwords securely. Supply these values only to the trusted build process through a local secret manager or protected environment.

| Variable | Value |
| --- | --- |
| `ANDROID_KEYSTORE_PATH` | Absolute path to the private keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Signing key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

Gradle rejects incomplete signing configuration. Keep credentials out of source, shell history, Gradle properties, build scans, uploaded logs and shared caches. Use an isolated build context and clear the environment afterward.

```console
python scripts/dev.py release
python scripts/release/verify.py --signed --output artifacts/signed
```

Signed verification requires a valid APK and an App Bundle signed with the same certificate. Separately compare the APK certificate fingerprint to the intended upload certificate using the Android SDK's `apksigner verify --print-certs artifacts/signed/app-release.apk`. This step protects against accidentally using the wrong valid key. Test installation and upgrade on a disposable target with the appropriate signing lineage. A Play app signing key can differ from the upload key.

## GitHub Actions

[Release](../../.github/workflows/release.yml) verifies an unsigned build on pushes to `main`. Signing and release creation require a manual dispatch. The standard push path does not upload release artifacts or create tags.

1. For a signed run, set repository Actions secrets `ANDROID_KEYSTORE_BASE64` (base64 of the keystore file) plus the two passwords and alias above. Base64 is reversible. Guard it like the key. Restrict who can change workflows, build scripts and release refs. Review the whole ref before giving it signing access.
2. Under **Actions → Release → Run workflow**, select the trusted ref and set `sign`. Keep `publication` at `none` for an artifact-only build. The build job decodes the key in runner temporary storage, removes it on exit and verifies signatures. Manual runs archive the verified distribution as `android-release` for 14 days.
3. To create a GitHub release, select an existing trusted **tag** for the reviewed commit, enable signing and choose `draft` or `publish`. The publication job checks the tag against the build commit, rechecks transferred checksums and creates a fresh checksum list for the public files. Only that job requests repository contents write access.

**Visibility matters.** Anyone able to download the workflow artifact can obtain the mapping and symbol archive. The GitHub release includes the APK, App Bundle, attribution files and checksums. The App Bundle itself embeds the R8 map and debug symbol metadata even though the separate debugging files are omitted. Do not use this public distribution path for confidential builds. Archive the verified files privately for as long as you support each release.

## Store delivery

GitHub release creation does not submit to Google Play. Configure the app and signing in Play Console, upload the verified signed AAB to an internal test track, inspect the generated APKs and crash metadata, and test an update from the previous store build. Complete the app's privacy, data safety and permission disclosures before a production rollout. Keep the exact commit, version code, certificate fingerprint, checksums, mapping and native symbols together. To correct a shipped problem, publish a compatible fix with a higher version code and preserve the installed database schema.
