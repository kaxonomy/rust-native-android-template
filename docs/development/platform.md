# Android platform services

Rust requests device work with `native_platform::ServiceCall`. Use a positive ticket unique among the session's outstanding requests and handle the matching `ServiceReply` when it arrives. A single request can carry up to 8,192 UTF-8 bytes per string or 8,192 bytes per credential value. Android applies stricter limits to fields such as permission names, MIME types, credential names and job names.

The Android app owns capability configuration in `ServicePolicy`. Its default policy disables every capability. The demo enables haptics, keyboard control and sharing. With networking enabled, the demo also allows device information and connectivity. Blank apps start with an empty policy. Construct one `AndroidServices` per Activity after `super.onCreate` and before it starts. Dispatch and close on the main thread. The adapter delivers typed replies on the main thread and runs credential I/O and background callbacks on a shared bounded worker.

| Capability | Host setup | Successful result |
| --- | --- | --- |
| `Permission` | Declare the specific dangerous permission in the manifest and add its exact name to `permissions`. | `Flag(true)` for an existing or newly granted permission. |
| `Notify` | Enable `-Pnotifications=true` at build time. Supply a `NotificationTarget` with a registered channel and small-icon resource. The notification source set declares `POST_NOTIFICATIONS`. Request it at runtime on Android 13 and later. | `Done` when posted. A repeat ticket replaces that platform notification. |
| `Clipboard` | No manifest permission. | `Done` after writing plain text to the system clipboard. |
| `Haptic` | No manifest permission. | `Flag` reports whether the View performed feedback. |
| `PickFile` | No storage permission. Supply a MIME type such as `image/*`. | `Text` containing the selected content URI with Android's temporary read access. |
| `Camera` | Add a dedicated app-owned, non-exported provider authority to `cameraAuthorities` and enable URI grants on the provider. Expose only capture output files through that provider. | `Done` when the camera reports success writing to the supplied `content://` destination. |
| `Share` | No manifest permission. | `Done` when the OS chooser opens for plain text. |
| `OpenUrl` | No manifest permission. Supply an absolute HTTPS URL with a host and no credentials. | `Done` when Android hands the URL to a handler. |
| `Keyboard` | Use a resumed Activity. Showing the keyboard requires a focused text editor. | `Done` when the display change is requested. |
| `SystemBars` | Use the attached Activity window. | `Done` after setting icon appearance. Set `lightIcons` to true for light foreground icons. |
| `DeviceInfo` | No manifest permission. | `Text` containing the Android API level. |
| `Connectivity` | Build the full preset, which declares `ACCESS_NETWORK_STATE`. | `Flag` reports whether Android has validated the active default network's internet access. |
| `Background` | Register each allowed job name in `jobs` with an app-owned, thread-safe enqueue callback. Names may use ASCII letters, digits, dots, underscores and hyphens, starting with a letter or digit, up to 128 characters. The callback should return promptly. | `Done` when the callback returns successfully. |
| `SecureStorage` | No manifest permission. Use credential names with the same format as job names. | `Done` after a write or delete, or `Bytes` after a read. |

A disabled capability returns `Disabled`. Invalid arguments return `Invalid`. Permission and provider restrictions return `Denied`, and a required manifest permission, channel, provider or absent credential can return `Missing`. A missing device handler or job registration returns `Unsupported`. Temporary OS, storage and key failures return `Unavailable`. Only one external prompt and one worker request can be pending per Activity. A conflicting request returns `Busy`.

Closing the adapter completes pending tickets with `Cancelled`. The recreated Activity drains any old external prompt result without applying it to a new ticket. Picker and camera dismissal also return `Cancelled`. Android's permission API reports a dismissed permission prompt as a denial. Worker cancellation discards queued work. An operation already running can finish, so an app callback that enqueues work should use its own idempotent job identity.

Secure storage keeps up to 128 records in the app's private no-backup directory. It encrypts each value using AES-GCM with a key held by Android Keystore and commits ciphertext through a same-directory atomic rename. Records survive an ordinary app restart. An existing record with a missing key, malformed bytes or failed authentication returns `Unavailable`. Replacing a record requires authenticating its current contents. An explicit delete can remove an unreadable record. Keep credential fields and outputs out of normal app snapshots, logs, notifications, sharing and preferences.
