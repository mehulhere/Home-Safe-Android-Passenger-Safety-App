package com.routeguard.app.evidence

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.ByteArrayOutputStream

internal data class PersonPhoto(val bytes: ByteArray, val confidence: Double)

internal fun capturePersonPhoto(bitmap: Bitmap, detect: (MPImage) -> Float?): PersonPhoto? =
    BitmapImageBuilder(bitmap).build().use { image ->
        val confidence = detect(image) ?: return null
        // Closing the MediaPipe image recycles the backing bitmap. Only the JPEG can outlive it.
        val bytes = ByteArrayOutputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 72, stream)) { "Evidence JPEG encoding failed" }
            stream.toByteArray()
        }
        PersonPhoto(bytes, confidence.toDouble())
    }

class PersonDetector(context: Context) : AutoCloseable {
    private val detector = ObjectDetector.createFromOptions(
        context,
        ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(
                BaseOptions.builder()
                    .setModelAssetPath("efficientdet_lite0.tflite")
                    .build(),
            )
            .setRunningMode(RunningMode.IMAGE)
            .setMaxResults(5)
            .setScoreThreshold(0.55f)
            .build(),
    )

    internal fun capture(bitmap: Bitmap): PersonPhoto? = capturePersonPhoto(bitmap) { image ->
        detector.detect(image)
            .detections()
            .asSequence()
            .flatMap { it.categories().asSequence() }
            .filter { it.categoryName().equals("person", ignoreCase = true) }
            .maxOfOrNull { it.score() }
    }

    override fun close() = detector.close()
}
