# Third-party code adapted in this project

## GPUPixel

Copyright © 2021 PixPark. All rights reserved.

The neighborhood weights and beauty blending approach in `VideoBeauty.kt` are
adapted from `src/filter/beauty_face_unit_filter.cc` in GPUPixel v1.3.1 (commit
`f33abfa5a802e0dfb04b98f9240a4f24b9d0eb96`), licensed under the Apache License,
Version 2.0. The shader was modified to use a CameraX external texture, sample
neighbors with edge-aware weights, and apply local skin smoothing and midtone
lift in a single pass. The GPUPixel SDK, face tracking models and native binaries
are not included.

Upstream: https://github.com/pixpark/gpupixel/tree/v1.3.1

See `LICENSE-GPUPIXEL` for the Apache License, Version 2.0.

## MediaPipe Face Landmarker

MediaPipe Tasks Vision and the Face Landmarker FP16 model are by the MediaPipe
Authors and licensed under the Apache License, Version 2.0 (license text in
`LICENSE-GPUPIXEL`). The app only uses facial geometry, not identity recognition
or expression classification. Inference runs entirely on the device.

- SDK: `com.google.mediapipe:tasks-vision:0.10.32`, https://github.com/google-ai-edge/mediapipe
- Bundled model: https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task
- Model card and license: https://huggingface.co/litert-community/MediaPipe-FaceLandmarker
- Model SHA-256: `64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff`

## MediaPipe HairSegmenter

The MediaPipe Authors' on-device hair segmentation model is licensed under the
Apache License, Version 2.0 (license text in `LICENSE-GPUPIXEL`). It is used
only to guide the forehead warp. No mask or frame leaves the device.

- Bundled model: https://storage.googleapis.com/mediapipe-models/image_segmenter/hair_segmenter/float32/1/hair_segmenter.tflite
- Model card and license: https://huggingface.co/litert-community/MediaPipe-ImageSegmenter-Hair
- Model SHA-256: `2628cf3ce5f695f604cbea2841e00befcaa3624bf80caf3664bef2656d59bf84`
