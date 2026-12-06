# Depth model assets

| Model | File | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| ZipDepth FP16 | `zipdepth_512x288_fp16.tflite` | 12330168 | `677c7eec5c8e3b7f66a2ebc137b9b0081c7244257f8d0db17a3ecf3e7b0f000b` |
| MiDaS-small W8A8 | `midas.tflite` | 17751672 | `b6192fd0e858fee9438f490f0226e69eea88b844e81ee6a573e0a0660d7a4d39` |

The ZipDepth export and MIT license are from PiliPlus CV10. [PiliPlus model assets](https://github.com/RayforLoy/piliplus_monado/tree/cv10-monado-rc6-20261201/apktool/assets) · [ZipDepth](https://github.com/kotthoff/zipdepth)

The MiDaS export is from Qualcomm AI Hub Models v0.68.0. The archive includes the tensor shapes, input range, quantization parameters and exporter versions. The MIT license accompanies the original model. [Pinned Qualcomm archive](https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/midas/releases/v0.68.0/midas-tflite-w8a8.zip) · [MiDaS](https://github.com/isl-org/MiDaS)

LiteRT 1.4.2 and the QNN runtime and delegate 2.51.0 are resolved by Gradle. Qualcomm's runtime terms are included in the published runtime and delegate AARs. [QNN runtime artifact](https://central.sonatype.com/artifact/com.qualcomm.qti/qnn-runtime/2.51.0) · [QNN delegate artifact](https://central.sonatype.com/artifact/com.qualcomm.qti/qnn-litert-delegate/2.51.0)
