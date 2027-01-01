# Moodwave third-party notices — vocal separation and lyrics

## Whisper / whisper.cpp (lyrics extraction)

- **OpenAI Whisper** code and model weights: MIT License. Copyright OpenAI.
- **whisper.cpp** (v1.9.6, https://github.com/ggml-org/whisper.cpp): MIT License. Copyright Georgi Gerganov and contributors. Included in `app/src/main/cpp/whisper.cpp` (source only; no model weights).
- **ggml** (part of whisper.cpp): MIT License.
- Whisper models (multilingual, include Persian) are downloaded on request from https://huggingface.co/ggerganov/whisper.cpp, not bundled in the APK. Size and SHA-256 are checked before use:
  - **ggml-base-q5_1.bin** (59,707,625 bytes, SHA-256 `422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898`)
  - **ggml-small-q5_1.bin** (190,085,487 bytes, SHA-256 `ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb`)
  - **ggml-medium-q5_0.bin** (539,212,467 bytes, SHA-256 `19fea4b380c3a618ec4723c3eef2eb785ffba0d0538cf43f8f235e7b3b34220f`)
- **Silero VAD** model **ggml-silero-v6.2.0.bin** (885,098 bytes, SHA-256 `2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987`), from https://huggingface.co/ggml-org/whisper-vad. Silero VAD is by the Silero Team, MIT License. In the full build it is bundled in `app/src/full/assets/models` and copied to app storage on first use.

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
