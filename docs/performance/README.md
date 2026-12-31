# Performance checks

Measure a release-like application on the slowest phone you intend to support. Keep the device, OS and ART versions, build flags, data, locale, screen refresh rate and thermal conditions fixed. Record the Git revision and tool versions. Take at least three independent runs. Compare medians under the same conditions. Investigate a change before replacing a reference file.

## Rust workloads

Run from the repository root on an otherwise idle machine with the pinned toolchain.

```console
python scripts/dev.py benchmark > run1.log
python scripts/dev.py benchmark > run2.log
python scripts/dev.py benchmark > run3.log
python scripts/test/compare_performance.py --record local-host.json run1.log run2.log run3.log
```

The [Rust harness](../../rust/bridge/benches/runtime.rs) first verifies its results. It calibrates each batch to about 2 ms, capped at 16,384 operations, warms up three batches and samples 41 batches. Each `BENCH` line reports the name, p50 and p95 nanoseconds per operation and sample count. Percentiles are nearest-rank percentiles of batch means. These are CPU-side costs. Scheduling, JNI and Android drawing are outside these timings.

| Workload | Included work |
| --- | --- |
| `frame_encode` and `request_decode` | Reusable output encoding and validated input decoding |
| `counter_reconcile` | One updated label in a four-node tree |
| `list_first_mount` | Validate and reconcile 10,000 prebuilt rows into creation and splice operations |
| `list_arc_noop` | Reconcile unchanged shared rows |
| `list_targeted_update` | Detect and emit one replacement in prebuilt 10,000-row declarations |
| `list_filter` | Scan 10,000 rows, copy the matching 1,000 and reconcile |
| `session_round_trip` and `session_stale_event` | Encode an appearance event, exchange and decode the frame, or reject a prebuilt stale request |

The [Linux reference](../../benchmarks/linux-host.json) records the median of three runs on a four-core Intel N100, Debian 12 x86_64, Linux 6.18.9, Rust 1.101.0, standard demo, optimized bench profile. This describes the reference checkout only. Generate a local baseline before assessing a different machine or application.

## On-device traces

Connect one physical Android device running API 29 or newer, unlock it, and keep it cool. Choose the device ABI. Confirm the benchmark build can replace any previous installation signed with your local debug key. On Windows use `gradlew.bat` when invoking Gradle directly.

```console
python scripts/dev.py benchmark --android --abis arm64-v8a
```

[Macrobenchmark](../../android/macrobenchmark/src/main/kotlin/dev/rustnative/macrobenchmark/AppBenchmark.kt) targets the R8-optimized, profileable, non-debuggable `.benchmark` package. It uses debug signing and the Rust release profile. Each test runs ten iterations. Cold and warm startup wait for the Android hierarchy to contain a rendered Rust screen. The Activity reports fully drawn at first pre-draw after mount. Compare initial display and full display time, and peak anonymous and file-backed RSS separately. Peak RSS during startup differs from idle footprint. The demo benchmarks time scrolling and a keyed row change while checking the visible result. Keep the demo in English or Spanish for these journeys. A blank app skips those two tests. Replace them with app-specific journeys.

Collect the AndroidX `*-benchmarkData.json` files and Perfetto traces under `android/macrobenchmark/build/outputs/connected_android_test_additional_output/`. Store them privately with the revision, device, preset and workload. Traces can include app data. Use a controlled test account if you add authentication. Watch thermal warnings and avoid consuming results from incomplete runs.

```console
python scripts/test/compare_performance.py --record phone.json before1.json before2.json before3.json
python scripts/test/compare_performance.py phone.json after1.json after2.json after3.json --tolerance 15
```

The comparator checks median startup and RSS, plus p95 CPU frame duration. It rejects changed measurement sets, device fingerprints, ART versions and compilation modes. Review frame overrun and jank in Perfetto as well. At 60, 90 and 120 Hz the entire display pipeline has 16.67, 11.11 and 8.33 ms per frame respectively. CPU duration alone cannot prove those deadlines. Compare idle CPU, memory, GPU work and battery separately on real hardware. Add an app-specific Baseline Profile when repeated traces justify the extra artifact.

## JNI

Run the instrumentation suite on the selected Android target. Use the project's current package in the test class name if you select one method. The debug benchmark test logs three `NativeBenchmark` lines. Capture only those lines from a single run with Android Studio Logcat or ADB.

```console
cd android
./gradlew :app:connectedDebugAndroidTest -Pabis=x86_64
adb logcat -d -s NativeBenchmark:I > ../jni.log
```

The version call measures one JNI crossing plus timer overhead. Mount includes Kotlin encoding, JNI, construction of a fresh Rust session, reconciliation, response decoding and validation. The batch sends two lifecycle events. Storage is disabled by passing an empty files directory. View inflation and application are outside these numbers. Compare one run per file, trimming any earlier runs retained in Logcat. Use the same comparator and a separate reference for each app, ABI and device.

## Emulator observations

For functional verification, run each benchmark once in AndroidX dry-run mode.

```console
python scripts/dev.py benchmark --android --smoke --abis x86_64
```

The template's first three runs used the standard demo, an Android 15 Google APIs x86_64 AVD, two virtual cores, 2 GiB RAM, a 1080 × 2400 display at 420 dpi and 60 Hz, and software graphics. The host was the Linux machine described above. The regular AndroidX check rejected this environment with `EMULATOR`. These dry-run observations prove the paths produced measurements. They cannot establish physical-device performance. The reported frame times exceeded every display budget above.

| AndroidX measurement | Run 1 | Run 2 | Run 3 |
| --- | ---: | ---: | ---: |
| Cold initial display, ms | 1603.2 | 1837.9 | 2083.5 |
| Cold full display, ms | 3292.2 | 3321.2 | 3501.3 |
| Warm initial display, ms | 926.1 | 4179.4 | 929.5 |
| Warm full display, ms | 1931.7 | 5783.9 | 1957.1 |
| Cold peak anonymous RSS, KiB | 42396 | 42348 | 42260 |
| Cold peak file RSS, KiB | 82816 | 82900 | 83176 |
| Warm peak anonymous RSS, KiB | 49952 | 49896 | 49868 |
| Warm peak file RSS, KiB | 85056 | 85092 | 85132 |
| Scroll CPU frame p95, ms | 197.2 | 190.1 | 158.9 |
| Row update CPU frame p95, ms | 181.7 | 173.4 | 223.9 |

Dry-run output includes individual text summaries and traces. Use real benchmark mode for the JSON comparator. The separate [debug JNI reference](../../benchmarks/android-35-jni-debug.json) contains medians from three instrumentation runs on this AVD. The mount p50 ranged from 2.20 to 21.20 ms. Avoid hard timing gates on emulated devices.

## Release size

Build the standard APK with the same ABIs and signing mode for each comparison. Run from the repository root.

```console
python scripts/dev.py release --preset standard
python scripts/test/check_apk.py android/app/build/outputs/apk/release/app-release-unsigned.apk --variant release --preset standard --abis arm64-v8a,armeabi-v7a,x86_64 --json > size.json
python scripts/test/compare_performance.py benchmarks/standard-release.json size.json --tolerance 10
```

The comparison measures the universal APK and each uncompressed native library separately. A Play Store download contains the splits selected for one device. The universal APK, AAB, symbol archive and Play download sizes are different quantities. Track each product with its own reference. A new app should record its own size reference once its initial content is in place.

## Regression policy

The comparator returns 0 for a matching run within the budget, 1 for a regression and 2 for missing, incompatible or malformed evidence. It defaults to a 20% upper tolerance. Use a tighter budget for size. Use `--record` with a new path and inspect the diff before adopting a new reference. Timing budgets on shared CI hosts are noisy. Keep the repeatable APK comparison automated and use dedicated hardware for timing decisions.
