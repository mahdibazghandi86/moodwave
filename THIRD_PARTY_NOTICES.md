# Moodwave third-party notices — vocal separation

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
