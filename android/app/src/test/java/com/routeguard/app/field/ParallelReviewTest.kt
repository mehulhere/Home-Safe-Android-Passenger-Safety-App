package com.routeguard.app.field

import com.google.common.truth.Truth.assertThat
import com.routeguard.app.core.*
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParallelReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val route = listOf(GeoPoint(.0,.0),GeoPoint(.0,.05))
    private fun reading(i: Int, side: Double) = FieldReading(i*1000L,i*1000L+50,
        Math.toDegrees(side/6371000),Math.toDegrees((50+i*8.0)/6371000),4.0,8.0,true,90.0)
    private fun simulate(returnAt:Int=999, skip:IntRange=IntRange.EMPTY, margin:Double=9.0,
                         competing:Int=999, stop:Int=180): List<ReviewEvent> {
        val review = ParallelReview(route) { window ->
            assertThat(window).hasLength(61)
            assertThat(window[58][4]).isWithin(.0001).of(0.0)
            assertThat(window[60][4].isNaN()).isTrue()
            margin
        }
        val events = mutableListOf<ReviewEvent>()
        for (i in 0..stop) {
            if (i>=2 && i-2 !in skip) review.velocity(ShadowVelocity(8.0,0.0,(i-2)*1000L))
            val r=reading(i,if (i in 30 until returnAt) 20.0 else 0.0)
            review.fix(r,0.0,i==60,i==competing)?.let(events::add)
        }
        return events
    }
    @Test fun silentReviewRequiresActualReturnAndCannotRunPastItsDeadline() {
        val clear=simulate(returnAt=90)
        assertThat(clear.map { it.verdict }).containsExactly("review","would_clear").inOrder()
        assertThat(clear.last().measuredMs).isEqualTo(92000L)
        val timeout=simulate()
        assertThat(timeout.last().measuredMs).isEqualTo(180000L)
        assertThat(timeout.last().evidence).isEqualTo("deadline")
        assertThat(simulate(stop=65).single().verdict).isEqualTo("review")
        assertThat(simulate(competing=78).last().evidence).isEqualTo("independent_evidence")
    }
    @Test fun missingOrConflictingEvidenceLeavesOriginalAlarmUntouched() {
        assertThat(simulate(skip=15..17).single().evidence).isEqualTo("track")
        assertThat(simulate(skip=15..16).first().verdict).isEqualTo("review")
        assertThat(simulate(margin=8.0).single().evidence).isEqualTo("motion")
        assertThat(simulate(skip=64..65).last().evidence).isEqualTo("fresh_evidence")
    }
    @Test fun recordingMarkersRecoverWithExactRelativeTimeAndManualTags() {
        val dir=folder.newFolder()
        val archive=FieldArchive(dir)
        val id=archive.begin(null,0,"mock",35)
        archive.mark(id, DriveMarker(1200,DriveEvent.PhoneMoved))
        File(dir,"$id/markers.ndjson").appendText("{")
        archive.append(id,listOf(reading(0,.0),reading(4,.0)))
        archive.recover()
        archive.annotate(id,Placement.Hand,TripLabel.FollowedRoute)
        val info=archive.list().single()
        assertThat(info.markerCount).isEqualTo(1)
        assertThat(info.gpsGaps).isEqualTo(1)
        assertThat(info.placement).isEqualTo(Placement.Hand)
        assertThat(info.label).isEqualTo(TripLabel.FollowedRoute)
        val bytes=ByteArrayOutputStream()
        archive.export(bytes)
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            val files=generateSequence { zip.nextEntry }.associate { it.name to String(zip.readBytes()) }
            assertThat(files.getValue("$id/markers.ndjson")).contains("1200")
            assertThat(files.getValue("$id/meta.json")).contains("FollowedRoute")
        }
    }
}
