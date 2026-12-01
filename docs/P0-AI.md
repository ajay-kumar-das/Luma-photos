# Phase 0 offline Android AI feasibility

PR #7 adds six isolated `ai*` app flavors to the existing five-module architecture. The Compose baseline and the native and Coil probes have no AI dependency or assets. An AI flavor launches a bundled fixture check without media permissions. `aiRuntime` loads the runtime and reports its version. The four individual capability flavors and `aiCombined` reach real ONNX inference from their minified entry points.

## Candidate comparison

| Capability | Candidate evaluated in the Android probe | Alternatives and decision |
| --- | --- | --- |
| OCR | PaddleOCR PP-OCRv6 tiny ONNX, 4,462,639 bytes, Apache-2.0. Multilingual CTC recognizer. The experiment handles a pre-cropped line with variable content width padded to 320 × 48. | English PP-OCRv4 from RapidOCR is 7,653,044 bytes and 97 output classes. Tesseract English `tessdata_fast` is 4,113,088 bytes plus a separate C++ runtime and returned 4/6 exact lines on the earlier host fixture. PP-OCRv6 shares the ONNX runtime with vision. Document layout, text-region detection, reading order and representative language accuracy remain open. |
| Face detection | YuNet 2023mar INT8, 100,416 bytes, MIT. 640 × 640 BGR input, score decoding and nonmaximum suppression. | Android `FaceDetector` needs no app weights. The probe records its detection count on the same portraits after resize and RGB565 conversion. Its framework interface supplies position, pose, confidence and eye distance. The smaller native interface is a baseline and supplies no identity vector. |
| Face embeddings | OpenCV Zoo SFace 2021dec INT8, 9,896,933 bytes, Apache-2.0. A 128-value vector and cosine comparison on fixed cropped faces. | InsightFace publishes smaller mobile architectures, but its public pretrained weights are restricted to noncommercial research. SFace uses the same runtime as YuNet. Multiple source photos per person, alignment, separation across demographic/pose/light groups and model training provenance require review before selection. |
| Labels | MobileNetV2 2022apr INT8, 3,655,033 bytes, Apache-2.0. ImageNet top-1 over a fixed 1,000-class vocabulary. | A compact LiteRT classifier could reduce runtime cost after conversion and accuracy checks. MobileNet's vocabulary limits gallery relevance and provides no bounding boxes. ML Kit labeling adds a vendor SDK whose terms disclose metrics. |
| Semantic retrieval | Reuse MobileNet scores for a zero-additional-weight image-to-image retrieval check using cosine similarity. | Three mirrored queries against three source photos test a similarity path. They provide no text-to-image validation. Apple MobileCLIP2-S0 has 11.4M image and 63.4M text parameters and its official research weights have a noncommercial research grant. Full semantic search remains a production feasibility decision. |

Model versions, pinned revisions, input normalization, dictionaries and model/fixture notices travel with the probe. The included weights retain their upstream licenses. [OpenCV Zoo model revision](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models) · [PaddleOCR model card](https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/tree/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30) · [InsightFace model terms](https://github.com/deepinsight/insightface/blob/master/python-package/docs/model_zoo.md) · [MobileCLIP model terms](https://github.com/apple-aiml-research/ml-mobileclip/blob/main/LICENSE_MODELS)

| Runtime | Evidence and trade-offs |
| --- | --- |
| ONNX Runtime Android 1.23.2, MIT | One CPU runtime loads all four ONNX candidates including their quantized operators. The Maven AAR declares API 24 minimum and verified ARM64 ELF segments are 16 KiB aligned. Both ARM64 libraries total 19,448,264 uncompressed and 7,003,760 compressed bytes *in the AAR*. Kotlin uses supported Java JNI bindings with the upstream R8 keep rule. The license and third-party notices are from Microsoft's OS-independent, version-matched distribution. The packaged build enables zero optional providers and explicitly disables telemetry. |
| ONNX Runtime 1.18.0, 1.24.3 and 1.27.0 | 1.18.0 is smaller but the measured ARM64 runtime uses 4 KiB ELF alignment. 1.24.3 and 1.27.0 main libraries are 25,831,632 and 27,985,944 bytes uncompressed, 9,448,665 and 10,255,867 compressed in their AARs. Both are larger than 1.23.2. Compare current reduced-operator builds before production and include minimum platform and security support in that decision. |
| Standalone LiteRT, Apache-2.0 | Maintained Android CPU/GPU/NPU runtime and a strong candidate for a smaller production package. These ONNX graphs include quantized operator variants that require conversion, compatibility and numerical parity verification. No Play Services runtime or model downloads are used. |
| MNN, Apache-2.0 | Maintained Android CPU and optional OpenCL/Vulkan runtime. Worth measuring a selective build if ONNX or LiteRT budgets fail. Requires JNI and conversion validation for the four model families. |
| OpenCV 4.12.0 Android, Apache-2.0 | Earlier host DNN loads the three vision graphs. The Android AAR's ARM64 libraries total 24,757,992 uncompressed and 9,746,373 compressed AAR bytes. The full runtime is heavier, and OCR and output parity need a separate integration investigation. |
| AICore and ML Kit | Gemini Nano depends on supported device and installed model availability. Its foreground-only inference and quotas conflict with background indexing. Google documents ML Kit performance and usage metrics. Neither appears in the probe graph. |

[ONNX Runtime Android build and R8](https://onnxruntime.ai/docs/build/android.html) · [ONNX Runtime Android Maven artifact](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.23.2/) · [LiteRT Android](https://developers.google.com/edge/litert/android) · [MNN](https://github.com/alibaba/MNN) · [AICore capabilities and quotas](https://developers.google.com/ml-kit/genai) · [ML Kit terms](https://developers.google.com/ml-kit/terms)

## Ownership and verification boundaries

- The app-scoped probe uses one nonwaiting permit before dispatch. The worker reads only bundled validated bytes, preprocesses bounded images, and retains one CPU session at a time. Every native input, result, run option, and session has a lexical owner. The runtime's platform library and environment stay loaded after first use. Closing the model session releases its graph and owned postprocessing buffers.
- Android cancellation sets the native run termination flag, with close synchronized against cancellation. It keeps the permit until native execution and cleanup exit. Session creation cannot be interrupted through the Java API. Cancellation prevents starting further model work and suppresses result delivery. The Activity cancels on stop and supports user cancellation. No persistent index or background worker is created.
- The AI flavor reads synthetic and fixed licensed fixture assets only. It uses no media grants, network permissions, model download paths, telemetry providers or cloud SDK. Offline emulator verification checks a clean install and airplane mode. Packaging checks compare the actual model digests, packaged notices, ARM64 libraries and ELF page alignment, package size, 16 KiB ZIP alignment, and the existing offline/backup policy. The Gradle gate also checks the SHA-256 of the Maven AAR.
- The APK compresses native entries at install time. Record packaged and extracted bytes separately. The 25,000,000-byte ceiling applies to the complete APK. The combined probe's remaining headroom is not a guarantee for the full app.

## Reproduction and preliminary evidence

```bash
./gradlew :app:verifyAiRuntime :app:assembleRelease
tools/check-apks.sh
python3 -m unittest discover -s tools -p 'test_p0_*.py' -v
python3.12 -m venv /tmp/luma-ai-host
/tmp/luma-ai-host/bin/pip install 'onnxruntime==1.23.2' 'numpy==2.5.5' 'pillow==12.1.1'
/tmp/luma-ai-host/bin/python tools/p0-ai-host.py
```

The host comparison used the checked-in fixtures with ONNX Runtime 1.23.2 CPU on Linux x86-64. CER and WER were 0% on four synthetic lines. YuNet correctly localized both public-domain portraits at IoU ≥0.5 and made no detections on one blank frame. The same-source flipped face scored 0.932 cosine and the different person scored 0.026. The classifier hit two of three labels (cat, coffee; the rocket was labeled obelisk). Three of three mirrored-image queries retrieved their own originals. This miniature corpus demonstrates reproducible execution, limited correctness, and a clear classification miss. It provides no estimate of production accuracy, cross-domain generalization, memory, throughput or energy.

GitHub Actions builds separate minified ARM64 packages and an x86-64 emulator-only release using `-PaiEmulator=true`. Use a fresh API 29 AOSP emulator and a temporary test-signed x86-64 combined artifact with `python3 tools/p0_ai_emulator.py <signed-combined.apk>`. The harness records actual result metrics and fails if the minified APK reports a partial or unexpected result. The first successful Android functional run reported 1.852% CER and 10.0% WER across four lines. YuNet reported 100% precision and recall on the two annotated portraits and one blank input, and the native Android detector returned three detections across the two portraits. SFace cosine scores were 0.932 and 0.026. Labels reached 2/3 top-1 and image retrieval reached 3/3 recall@1. These are Android API 29 x86-64 guest results for the local synthetic and licensed fixtures. [Clean-install Android fixture evidence](https://github.com/ajay-kumar-das/Luma-photos/actions/runs/46242928871/artifacts/15303375161)

The [PR #7 report](https://github.com/ajay-kumar-das/Luma-photos/pull/7) records exact-commit CI, emulator status, APK hashes and sizes.

## Production decision

Use the single ONNX CPU runtime for the Phase 0 experiment. Production selection stays open until larger accuracy sets, physical API 29+ CPU and delegate tests, steady-state memory, 60/120 Hz coexistence, battery and thermal costs, and complete app APK headroom are measured. Revisit a reduced ONNX build or a curated standalone LiteRT build. Preserve full OCR, grouping and label requirements. [Physical validation and production gates](https://github.com/ajay-kumar-das/Luma-photos/issues/8)
