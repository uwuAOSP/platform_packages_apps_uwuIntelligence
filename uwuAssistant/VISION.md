<!--
SPDX-FileCopyrightText: The uwuAOSP Project
SPDX-License-Identifier: Apache-2.0
-->
# On-device image recognition

These app-specific weights are loaded from uncompressed APK assets using
the shared ONNX Runtime Android prebuilt. They require no downloads at
runtime. `assets/vision/vision-NOTICE` includes the license texts.

* [MobileNetV2 opset 12](https://github.com/onnx/models/tree/main/validated/vision/classification/mobilenet)
  from the ONNX Model Zoo, Apache-2.0. SHA-256
  `c0c3f76d93fa3fd6580652a45618618a220fced18babf65774ed169de0432ad5`.
  The classifier estimates one of 1,000 ImageNet categories. Its suggestions
  can be inaccurate for unfamiliar objects and crowded scenes.
* [PixelFlow English and Chinese labels](https://github.com/ShoufaChen/PixelFlow/blob/main/imagenet_en_cn.py),
  MIT. Source SHA-256
  `82f8003927d49f613d6d0798cc637bb6125d35bf907996e657e8bf9be80ced3b`.
  `objects.tsv` contains the first English and Chinese names for each class
  in model output order.
* [PP-OCRv4](https://github.com/PaddlePaddle/PaddleOCR), Apache-2.0,
  converted by [RapidOCR](https://github.com/RapidAI/RapidOCR). Extract the
  Chinese detection and recognition ONNX files from
  [rapidocr-onnxruntime 1.4.4](https://pypi.org/project/rapidocr-onnxruntime/1.4.4/),
  wheel SHA-256
  `971d7d5f223a7a808662229df1ef69893809d8457d834e6373d3854bc1782cbf`.
  The original recognition model contains a UTF-8 dictionary with a
  supplementary character. Export the single `character` metadata value
  verbatim to `text-alphabet.txt` after its two SPDX comment lines and
  append a newline. Remove `metadata_props` with onnx 1.18.0 before saving
  `text-rec.onnx`. The serialized inference graph is unchanged, SHA-256
  `e99d80dbc3f09a4b5750818131a04d9db2770537dc894aafbc551ff2dbbebff7`.
  * `text-det.onnx` SHA-256 `d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9`.
  * Original recognizer SHA-256 `48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b`.
  * `text-rec.onnx` SHA-256 `a727b77a88ae7f4168cccd48a2ea887689ff00aefb01e02649bd65fa19e7d29c`.
  * `text-alphabet.txt` SHA-256 `e191754654011b92a9f7633f1409cd72da24b99226d1a58f2ca2c647f2a4b910`.
