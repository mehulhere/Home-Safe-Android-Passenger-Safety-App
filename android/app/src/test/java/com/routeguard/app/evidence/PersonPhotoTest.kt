package com.routeguard.app.evidence

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PersonPhotoTest {
    @Test
    fun positiveFrameIsEncodedBeforeMediaPipeRecyclesItsBitmap() {
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val photo = requireNotNull(capturePersonPhoto(bitmap) { 0.75f })

        assertThat(bitmap.isRecycled).isTrue()
        assertThat(photo.confidence).isEqualTo(0.75)
        val decoded = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size)
        assertThat(decoded.width).isEqualTo(32)
        assertThat(decoded.height).isEqualTo(24)
    }

    @Test
    fun frameWithoutAPersonIsReleasedWithoutProducingEvidence() {
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        assertThat(capturePersonPhoto(bitmap) { null }).isNull()
        assertThat(bitmap.isRecycled).isTrue()
    }
}
