# prebuilt

`litertlm-android-0.19.1.aar` is LiteRT-LM for Android, unchanged, from Google's Maven repository
(`com.google.ai.edge.litertlm:litertlm-android:0.19.1`, Apache License 2.0; the licence and the
third party notices are inside the AAR). ZeroEngine uses it for the optional AI summary.

Why 0.19.1: the Qwen3 0.6B file the summary downloads (`Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm`,
weights in an external section) needs LiteRT-LM 0.19 or newer; 0.16.1 and older do not pass the user's
message to the model. Releases from 0.17 on are built with Kotlin 2.4, the tree has Kotlin 2.2, so
ZeroEngine compiles with `-Xskip-metadata-version-check`.
