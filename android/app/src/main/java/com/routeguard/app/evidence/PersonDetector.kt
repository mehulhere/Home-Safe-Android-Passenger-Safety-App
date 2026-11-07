package com.routeguard.app.evidence

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector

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

    fun highestPersonConfidence(bitmap: Bitmap): Float? {
        val image = BitmapImageBuilder(bitmap).build()
        return try {
            detector.detect(image)
                .detections()
                .asSequence()
                .flatMap { it.categories().asSequence() }
                .filter { it.categoryName().equals("person", ignoreCase = true) }
                .maxOfOrNull { it.score() }
        } finally {
            image.close()
        }
    }

    override fun close() = detector.close()
}
