# MuPDF uses JNI: native code looks up Java classes, fields and methods by name.
-keep class com.artifex.mupdf.fitz.** { *; }

# Tesseract4Android uses JNI: native code looks up Java classes, fields and methods (for example
# TessBaseAPI.mNativeData and onProgressValues) by name.
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }

# ONNX Runtime uses JNI: native code looks up ai.onnxruntime classes, fields, methods and
# constructors (OnnxTensor, OrtSession$Result, OrtException, ...) by name.
-keep class ai.onnxruntime.** { *; }
