<!--
SPDX-FileCopyrightText: The uwuAOSP Project
SPDX-License-Identifier: Apache-2.0
-->
# Restoring the voice encoder

The large encoder is stored as a deterministic gzip stream in
`voice/models`, split into 48 MiB parts. Source `build/envsetup.sh` from the
Android tree or run `bash vendorsetup.sh` from this module before building.
The script verifies the uncompressed SHA-256 digest and replaces the file
atomically. Only the restored models belong in `assets`.

To replace the encoder, remove its previous parts, run the following command from
the module directory with `model` set to the asset path, and update its digest
in `vendorsetup.sh`.

```sh
gzip -n -9 -c "$model" | split -d -a 2 -b 48M - "voice/models/${model##*/}.gz.part"
sha256sum "$model"
```

# Offline Mandarin recognition

* [Streaming Zipformer Mandarin, int8](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30.tar.bz2)
  ([Apache-2.0 model card](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-zh-2025-06-30)).
  Archive SHA-256 5a2832047ea1f97dd0dc595b816c230c4bafad65cfc0341fa57517cadc50afd0.
  The encoder, decoder, joiner and vocabulary are in assets/zipformer.

The shared Java and JNI components are provided by
`vendor/uwu-prebuilts/sherpa-onnx` and use the runtime in
`vendor/uwu-prebuilts/onnxruntime`.
