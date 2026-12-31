# Moodwave third-party notices — vocal separation and lyrics

## Whisper / whisper.cpp (lyrics extraction)

- **OpenAI Whisper** code and model weights: MIT License. Copyright OpenAI.
- **whisper.cpp** (v1.9.6, https://github.com/ggml-org/whisper.cpp): MIT License. Copyright Georgi Gerganov and contributors. Included in `app/src/main/cpp/whisper.cpp` (source only; no model weights).
- **ggml** (part of whisper.cpp): MIT License.
- Model **ggml-base-q5_1.bin** (multilingual, includes Persian; 59,707,625 bytes, SHA-256 `f7281981ea64b4a35ef015429ccde6a35b6f8a0b576898f78743859120c3e8a4`) is downloaded on request from https://huggingface.co/ggerganov/whisper.cpp, not bundled in the APK. Size and SHA-256 are checked before use.

## LRCLIB (online lyrics lookup)

- https://lrclib.net provides free lyrics lookup without an API key. The app sends only title, artist, album and duration when the user taps "Search online (LRCLIB)"; no audio is uploaded.
- Lyrics texts belong to their authors; lookup results are cached locally for personal display.
- LRCLIB coverage for Persian songs is limited. This is a best-effort optional service, not a source of the app's own content.

## Model: UVR-MDX-NET-Voc_FT.onnx

- File: `UVR-MDX-NET-Voc_FT.onnx` (66,762,490 bytes, SHA-256 `534b2070fcc7df514b13ef660dc8cbb328679c2374d04354a5c42bb14ecce111`).
- Trained by Anjok07 and aufr33 (Ultimate Vocal Remover core developers).
- Architecture and training code: MDX-Net / KUIELab-MDX-Net, KUIELab and Woosung Choi et al., MIT license — https://github.com/kuielab/mdx-net
- License and credit for the model: the Ultimate Vocal Remover project states that its code is MIT-licensed and asks app developers to honor the MIT license by crediting UVR and its developers — https://github.com/Anjok07/ultimatevocalremovergui (License section). The model weight file has no separate license file of its own; this notice relies on the UVR project statement.
- Download mirror: https://huggingface.co/aaatmy/uvr-mdx-net-onnx (unmodified copy of the public UVR model release; NOTICE.md and SHA256SUMS). The app pins the SHA-256 above and refuses a different file.
- The model is not bundled in the APK. It is downloaded once on user request and runs on the phone offline.

## ONNX Runtime for Android

- `com.microsoft.onnxruntime:onnxruntime-android:1.31.1`
- Microsoft Corporation, MIT license — https://github.com/microsoft/onnxruntime

## Other libraries already used by Moodwave

- Media3 / ExoPlayer, AndroidX, TensorFlow Lite, Kotlin coroutines and Compose keep their own licenses (Apache-2.0, MIT, etc.) as before.
