<!--
SPDX-FileCopyrightText: The uwuAOSP Project
SPDX-License-Identifier: Apache-2.0
-->
# Restoring the large voice models

The two large ONNX files are stored as deterministic gzip streams in
`voice/models`, split into 48 MiB parts. Source `build/envsetup.sh` from the
Android tree or run `bash vendorsetup.sh` from this module before building.
The script verifies the uncompressed SHA-256 digests and replaces each model
atomically. Only the restored models belong in `assets`.

To replace a model, remove its previous parts, run the following command from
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

# Offline Mandarin synthesis and shared runtime

* [sherpa-onnx v2.0.4](https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar)
  (Apache-2.0, bundled ONNX Runtime under MIT), archive SHA-256
  0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087.
  The arm64 JNI library and classes.jar (sherpa.jar) are unmodified.
* [MeloTTS Chinese-English](https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-melo-tts-zh_en.tar.bz2)
  (MIT, MyShell.ai, see assets/melo/LICENSE), archive SHA-256
  826530766943389dad1512371db97997f51676922039268178105d79b5db8217.
  The model, lexicon, tokens and normalization rules are in assets/melo.

MIT License

Copyright (c) Microsoft Corporation

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
