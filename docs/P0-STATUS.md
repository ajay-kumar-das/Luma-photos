# Phase 0 status

PR #7 is the Phase 0 review branch. The review boundary remains in effect. Phase 1 follows architect approval and merge of Phase 0.

## Build and review findings

- CI #120 rejected AGP's generated self-reference. The positive architecture gate passed in #126 at `293c85d`. That run then stopped at 27 core Detekt findings. The gate inspects every configuration for forbidden inter-module references. A separate test injects `:data -> :engine` and requires that exact rejection. [CI #120](https://github.com/ajay-kumar-das/Luma-photos/actions/runs/46136690648) · [CI #126](https://github.com/ajay-kumar-das/Luma-photos/actions/runs/46136891034)
- Added the official Gradle 8.11.1 wrapper and distribution SHA-256 `f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6`. The wrapper JAR also matched Gradle's published SHA-256. CI checks the wrapper and uses JDK 17, pinned dependency versions, and the declared Android SDK packages. Detekt and ktlint report source violations directly. [Gradle checksums](https://gradle.org/release-checksums/)
- The branch targeted API 35 while the product requires the current submission API. Set compile and target SDK to 36, with minimum API 29. The package measurement covers the ARM64 configuration. ARM32 remains an optional separate validation. [Google Play target policy](https://support.google.com/googleplay/android-developer/answer/11926878) · [Android SDK setup](https://developer.android.com/about/versions/16/setup-sdk)
- Native decoding has bounded nonwaiting admission. Cancellation signals the resolver. The decode permit stays with the worker until native work returns, and exceptions complete the caller. Duplicate in-flight keys get typed backpressure. The thumbnail session authorizes before decoding and on all publication paths. Epoch advancement cancels old work and clears the byte-weighted cache. Unpublished bitmaps are recycled by their owner. Published references are read-only, and consumers must drop them on scope changes.
- Visibility trims cache independently of pressure. The monitor samples system pressure at foreground entry, handles available trim callbacks, and observes power saver and thermal changes. A healthy foreground sample is system-wide and provides no measurement of app memory recovery. Foreground interaction, pressure, power saver, and the existing heavy-session lease gate govern admission. Durable workload constraints and integration belong to later phases.

## Verification evidence

The original local suite recorded 35 core tests and 14 engine tests in each of debug and release, for 63 executions with zero failures. The handset follow-up adds three native probe permission tests in each build type, covering legacy storage, Android 13 and Android 14+ grants. Core Kover line coverage was 106 of 107 lines, or 99.07%. Android release lint ran in app, data, engine and feature and reported zero errors. Nonfatal advisories remain for newer dependency versions, optional ChromeOS ABI support, and the placeholder shell's launcher icon. The architecture regression confirmed rejection of the injected edge. [First green push run](https://github.com/ajay-kumar-das/Luma-photos/actions/runs/46139402700) · [First green PR run](https://github.com/ajay-kumar-das/Luma-photos/actions/runs/46139408097)

The first hosted follow-up failed because `sdkmanager` was outside PATH. CI now uses the declared SDK root and installs the two packages only when needed. The next run exposed a ktlint parameter layout finding, which was formatted and rechecked locally. [Hosted SDK failure](https://github.com/ajay-kumar-das/Luma-photos/actions/runs/46139015723) · [Hosted format failure](https://github.com/ajay-kumar-das/Luma-photos/actions/runs/46139246062)

## Release artifacts

The minified, resource-shrunk baseline contains the Compose shell. The native and Coil probes reach the monitor, access policy, cache and native decoder from launchable activities, so their sizes capture code retained by R8. The Coil probe adds `coil-core:3.1.0` under Apache-2.0 and uses the same native fetcher and cache. Coil memory, disk, network caches, and service discovery are disabled in the probe. The comparison holds the platform decoder and cache constant. The Coil path adds request dispatch and a publication authorization check. The license travels with the probe. Android 12+ backup and transfer rules exclude app data. Legacy backup is explicitly disabled by both manifest flags. The manifest gate checks every ARM64 release artifact for size and INTERNET permission. Model-inclusive APK feasibility remains open.

The ARM64 R8 builds at `51305d6cbfc8c6e924f18b98747b554b96c2bf50` measured the following unsigned APKs. This measurement includes Android 12+ backup rules and the Coil license. The follow-up also disables legacy full backups explicitly. The R8 maps show the monitor, cancellation bridge, thumbnail session and Android adapter in both probes, and the Coil loader in the Coil probe. All three APKs passed manifest and ZIP-alignment checks.

| ARM64 build | Bytes |
| --- | ---: |
| Compose baseline | 1,059,689 |
| Native thumbnail probe | 1,108,597 |
| Coil thumbnail probe | 1,278,032 |

The [PR #7 report](https://github.com/ajay-kumar-das/Luma-photos/pull/7) carries the measurements and CI links for the exact review revision.

## Offline model feasibility

The [Android offline AI experiment](P0-AI.md) adds real bundled OCR, face detection and embeddings, classification, and a limited image-to-image retrieval check with one standalone CPU runtime. The exact final PR report distinguishes hosted Android functional evidence, host measurements, and deferred physical release gates. The earlier host investigations below remain comparative evidence.

- Bundled ML Kit OCR, labeling and face detection can run against local input, but Google's terms disclose performance and usage metrics. The artifact POMs refer to the ML Kit Terms of Service, and the label and face POMs include Google Data Transport. The app does not adopt these SDKs. Google documents approximate increases of 4 MB per OCR script per architecture, 5.7 MB for labeling and 6.9 MB for face detection. Face detection also leaves the identity-embedding requirement open. [ML Kit terms](https://developers.google.com/ml-kit/terms) · [OCR](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) · [Labels](https://developers.google.com/ml-kit/vision/image-labeling/android) · [Faces](https://developers.google.com/ml-kit/vision/face-detection/android)
- Tesseract 5.5.0 and Apache-2.0 `tessdata_fast` 4.1.0 English weights are an offline OCR candidate. The pinned model is 4,113,088 bytes. Tesseract produced 4/6 exact matches and 11.32% character error on six synthetic lines. One-thread host wall time was 1,090.15 ms median including process start, with 27,364 KiB peak child RSS. This shared-host timing is a smoke measurement. Rotated, blurred, low-contrast samples drove the observed errors. A single English model cannot stand in for multilingual OCR. Android JNI size, clean-install airplane-mode tests, OCR accuracy on a representative corpus and Android timing are open. [Tesseract model and license](https://github.com/tesseract-ocr/tessdata_fast/tree/65727574dfcd264acbb0c3e07860e4e9e9b22185)
- OpenCV Zoo's INT8 YuNet detector (100,416 bytes, MIT), SFace embedding model (9,896,933 bytes, Apache-2.0), and MobileNetV2 label model (3,655,033 bytes, Apache-2.0) are candidate weights. The OpenCV 4.12.0 Android AAR has 24,757,992 bytes of uncompressed ARM64 JNI libraries and 9,746,373 bytes of those same entries compressed. The JNI footprint makes the general-purpose runtime a poor fit for default APK packaging. A reduced-operator runtime, smaller embedding model, or shared LiteRT runtime may be viable after measurement. With OpenCV 4.12.0 on Linux x86-64, one CPU thread, three warmups, and 20 blank-input runs, median/P95 CPU costs were 17.40/18.57 ms for detection, 56.42/63.01 ms for embedding, and 53.16/57.95 ms for labeling. The smoke test verified expected output shapes and finite values. Android runtime costs, model accuracy, label coverage, face grouping, pet and semantic benchmarks, multilingual OCR, and offline geography remain open. No model is selected for production. [Zoo models at the evaluated revision](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models) · [OpenCV Android AAR](https://repo.maven.apache.org/maven2/org/opencv/opencv/4.12.0/)

To repeat the host OCR probe, use Python with Pillow, Tesseract 5.5.0 and DejaVu Sans. Run the following from the repository root.

```bash
mkdir -p /tmp/luma-p0-models
curl -fL https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/65727574dfcd264acbb0c3e07860e4e9e9b22185/eng.traineddata \
  -o /tmp/luma-p0-models/eng.traineddata
tools/p0-ocr-probe.py /tmp/luma-p0-models/eng.traineddata /usr/share/fonts/truetype/dejavu/DejaVuSans.ttf
```

To repeat the vision smoke test, install `opencv-python-headless==4.12.0.88` and `numpy==2.2.6` in a host virtual environment. Run `tools/p0-vision-probe.py /tmp/luma-p0-models`. It gives the pinned download URL for each missing model and verifies every SHA-256 before inference.

## Software closure and verification

- Both release probes require an explicit run of the bundled dataset. The timed batch uses exactly 100 manifest-verified synthetic JPEGs in the probe package's own subdirectory on primary shared storage. The probe validates owner, path, name, volume, publication state, current full permission, live revision and bytes. Selected-photo access is insufficient for the benchmark. There is no shared-folder fallback.
- The app checks live authorization in the accepted native worker, at publication and on cache hits. It checks the entire dataset again before it reports a successful batch. Timing covers the per-thumbnail policy, adapter and decoder path. Initial fixture verification and the final full-set check are outside the timed batch.
- Installation verifies the packaged archive and checks existing published content before reuse. An interrupted import can rewrite its own pending slot on retry. Cleanup is explicit and limited to rows matching the manifest, verified content and current identity. A corrupt or foreign row remains untouched. MediaStore exposes generation counters from API 30. API 29 uses the provider version, file size, modified time and the live content digest. Provider operations are separate calls, so physical revocation and changes outside the app still need device validation.
- CI runs all unit variants, the architecture positive and negative checks, Detekt, ktlint, release lint, the core coverage threshold and the minified release builds. Host tests cover log and archive integrity. The APK gate checks the actual ARM64 package size, 16 KiB alignment, manifest permissions, Android backup and transfer exclusions, and matching fixture assets in both probes. The baseline is checked for fixture asset absence. The [PR #7 report](https://github.com/ajay-kumar-das/Luma-photos/pull/7) records exact-commit CI, counts, coverage and measured APK bytes.

## Deferred physical validation

The owner deferred running physical benchmarks for software closure. The complete production model-inclusive APK budget, physical AI resource use, physical permission and lifecycle behavior, and production native-versus-Coil decision remain open. The [device validation issue](https://github.com/ajay-kumar-das/Luma-photos/issues/8) retains the original acceptance thresholds and device/workload matrix.

Use a dedicated ARM64 handset or test profile with Android SDK build tools 35.0.0, adb, and Python 3.11 or newer when that issue resumes. Sign each probe with a test key, install it, grant full photo access, and tap **Add or verify bundled test photos** inside that probe. The two probes use separate app-owned fixture directories. Use **Run bundled 100-photo benchmark** for a manual check or run the host harness offline. Use the exact signed APK installed on the device and an output directory that does not yet exist.

```bash
./gradlew :app:assembleRelease
tools/check-apks.sh
ANDROID_SERIAL="$serial" tools/p0-device-probe.sh native /path/to/signed-native.apk /tmp/luma-p0-native
ANDROID_SERIAL="$serial" tools/p0-device-probe.sh coil /path/to/signed-coil.apk /tmp/luma-p0-coil
```

Archive the signed APK hash, build SHA, handset configuration and run directory. The harness checks that the supplied APK matches the installed APK, matches the result against the run identifier and packaged fixture manifest, and captures cold process startup, one thumbnail batch, frame stats, PSS, thermal and Perfetto data. Its metadata records the harness checkout SHA separately from the APK hash so the operator can supply the actual APK build provenance. A valid capture contains a `complete` marker. The earlier one-device result of 100 thumbnails in 1,766 ms came from a previous probe and is not comparable with the current pipeline.

## Review boundary

The technical architect reviews the final SHA and owns the merge decision. Phase 1 starts from merged main after that review.
