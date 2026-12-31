# Native protocol v1

The Android renderer owns the `NativeBridge` class and a serial executor. Only that thread calls `version()`, `exchange(byte[])` and `close()`. The Rust binding uses `jni_mangle`, `EnvUnowned::with_env` and the JNI error policy to turn panics and JNI failures into Java exceptions. Release keeps unwinding enabled. The Kotlin worker catches failures, reports a category, and posts a retryable failure to the Activity. No native pointer, View reference or borrowed JVM buffer survives a call.

## Encoding

Each JNI byte array contains exactly one packet. The first four bytes are `52 4e 01 kk` in hexadecimal. The last byte identifies the payload below. Integers are canonical Postcard unsigned varints, at most 31 bits at this boundary. Enums use zero-based declaration order. A boolean is one byte, 0 or 1. Byte arrays, UTF-8 strings and sequences have an unsigned length prefix. Length counts bytes for strings and elements for sequences. Concatenated fields have no padding, keys, or endian-dependent words. Reject extra bytes and unknown tags.

| Kind | Payload, in order |
| --- | --- |
| 0 | Request epoch, base revision, serial, body |
| 1 | Frame epoch, base revision, revision, serial, can-go-back boolean, snapshot bytes, operation sequence |
| 2 | Single error byte, 1 malformed, 2 incompatible version, 3 stale, 4 invalid state, 5 capacity exceeded |

Mount (body 0) carries the environment followed by the last opaque snapshot. The environment contains the display name, app files directory, language tag, night/high-contrast/reduced-motion flags, version and build information, resolved module list and initial link path. Batch (body 1) carries an event sequence. Each event targets a stable positive node ID or the session itself. The Rust side validates target kind, enabled state, ancestor visibility and selection bounds before dispatch.

| Event | Payload |
| --- | --- |
| 0 Tap | ID |
| 1 Edit | ID, text |
| 2 Back | Empty |
| 3 Foreground | Active flag |
| 4 Link | URI |
| 5 Toggle | ID, checked flag |
| 6 Select | ID, zero-based option index or stable positive row key |
| 7 Dismiss | ID |
| 8 Appearance | Two 24-bit RGB dynamic accents for dark and light, 0 if absent |
| 9 Platform | Positive ticket, typed service outcome |

| Operation | Payload |
| --- | --- |
| 0 CreateView | ID, kind |
| 1 InsertChild | Parent, child, index |
| 2 UpdateText | ID, text |
| 3 SetLabel | ID, accessibility label |
| 4 ReplaceScreen | Root ID |
| 5 RemoveView | Detached leaf ID or retiring empty root |
| 6 RemoveChild | Parent, child |
| 7 MoveChild | Parent, child, final index |
| 8 UpdateProperties | ID, changed properties |
| 9 UpdateVisibility | ID, visible flag |
| 10 UpdateStyle | ID, style |
| 11 RequestFocus | ID |
| 12 ScrollTo | ID, RecyclerView index or ScrollView pixel offset |
| 13 StartAnimation | ID, motion |
| 14 SpliceRows | ID, index, remove count, replacement rows |
| 15 SetTheme | Resolved theme |
| 16 Platform | Positive ticket, typed service request |

Consult [Rust declarations](../../rust/ui/src/lib.rs), [theme](../../rust/design-system/src/lib.rs), [service types](../../rust/platform/src/lib.rs) and [Kotlin codec](../../android/renderer/src/main/kotlin/dev/rustnative/renderer/Wire.kt) for positional fields, widget ordinals and defaults. An unsigned RGB integer excludes alpha. A style uses dp and semantic font roles. Font sizes in the theme are sp. A row contains its key, title and subtitle.

## Synchronization and recovery

1. A retained ViewModel assigns a new positive epoch to each attachment. A fresh mount uses base 0 and receives revision 1. Within an epoch a reply must mirror the serial and base and advance revision by exactly one.
2. Only one batch is in flight. Pending input is bounded to 256 events. Consecutive edits targeting the same field and adjacent lifecycle updates may coalesce. A click between edits preserves their order. The main-thread acknowledgment follows application of the whole batch.
3. Rust computes one patch from the last rendered tree to the newest declaration. Its worker retains the session in thread-local storage. A newer Activity receives a fresh tree. Already accepted input from an old renderer drains in its original epoch. Its old reply cannot apply to the replacement Activity.
4. A stale base, invalid sequence or failed apply cannot become the base for a later patch. Kotlin attempts one fresh mount for recoverable failures. Continued failure invokes the host error UI. A failed transaction's serial cannot be replayed. The host saves the last acknowledged snapshot in a Bundle without waiting for a new reply. Events still in transit can be lost on process death.
5. Closing the ViewModel posts native cleanup to the same worker, then stops the executor. Dismissing a renderer releases listeners, pending images, adapters, animation callbacks and windows. The platform adapter owns the lifetime of any outstanding permission, picker or camera request.

## Limits and compatibility

| Item | Limit |
| --- | ---: |
| Request / response | 128 KiB / 2 MiB |
| Restorable snapshot | 48 KiB |
| Text or individual service payload | 8,192 UTF-8 bytes or binary bytes |
| Local text editor | 2,048 UTF-16 code units |
| Events per batch / operations per frame | 64 / 4,096 |
| Tree | 1,024 nodes, depth 32 |
| Options / list rows | 32 / 20,000 |

Keep payloads below both their local limits and the complete encoded frame limit. A frame containing many large strings can exceed the latter. Avoid adding secrets or full lists to saved state. Keep Android's IME composition and scroll position transient.

The app and renderer are packaged together. Bump the version on both sides for incompatible changes. Never reorder a published tag. Update [shared fixtures](../../tests/fixtures), the Rust integration tests and Kotlin WireTest intentionally. Run both directions on an Android device. A fixture match alone cannot establish thread, lifecycle, ABI or R8 behavior.
