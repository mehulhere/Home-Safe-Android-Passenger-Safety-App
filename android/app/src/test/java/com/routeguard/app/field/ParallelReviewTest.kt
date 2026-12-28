package com.routeguard.app.field

import com.google.common.truth.Truth.assertThat
import com.routeguard.app.core.*
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParallelReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val route = listOf(GeoPoint(.0,.0),GeoPoint(.0,.05))
    private fun reading(i: Int, side: Double) = FieldReading(i*1000L,i*1000L+50,
        Math.toDegrees(side/6371000),Math.toDegrees((50+i*8.0)/6371000),4.0,8.0,true,90.0)
    private fun simulate(returnAt:Int=999, skip:IntRange=IntRange.EMPTY, margin:Double=9.0,
                         competing:Int=999, stop:Int=180, step:Long=1000,
                         drift:Double=0.0, beyondStart:Boolean=false, beyondEnd:Boolean=false): List<ReviewEvent> {
        val path = if (beyondEnd) listOf(route.first(), GeoPoint(.0, Math.toDegrees(750.0/6371000))) else route
        val review = ParallelReview(path) { window ->
            assertThat(window).hasLength(61)
            assertThat(window[58][4]).isWithin(.0001).of(0.0)
            assertThat(window[60][4].isNaN()).isTrue()
            margin
        }
        val events = mutableListOf<ReviewEvent>()
        for (i in 0..stop) {
            fun time(j: Int) = j*1000L + maxOf(0, j-60)*(step-1000)
            if (i>=2 && i-2 !in skip) review.velocity(ShadowVelocity(8.0,if (i>=62) drift else 0.0,time(i-2)))
            val fix = reading(i,if (i in 30 until returnAt) 20.0 else 0.0)
            val r = fix.copy(measuredMs = time(i), receivedMs = time(i)+50, longitude = when {
                beyondStart -> Math.toDegrees(((i-10)*8.0-7.0)/6371000)
                else -> fix.longitude
            })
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
        fun kept(event: ReviewEvent, reason: String) {
            assertThat(event.verdict).isEqualTo("keep")
            assertThat(event.evidence).isEqualTo(reason)
        }
        kept(simulate(skip=15..17).single(), "track")
        assertThat(simulate(skip=15..16).first().verdict).isEqualTo("review")
        kept(simulate(margin=8.0).single(), "motion")
        kept(simulate(skip=64..65).last(), "fresh_evidence")
    }
    @Test fun routeExtensionCannotAnchorAReview() {
        assertThat(simulate(beyondStart = true, skip = 0..9).first().verdict).isEqualTo("keep")
    }

    @Test fun routeExtensionCannotCountAsAReturn() {
        assertThat(simulate(returnAt = 90, beyondEnd = true).last().verdict).isEqualTo("keep")
    }

    @Test fun tenShortIntervalsCanBeFollowedByAnEligibleWindow() {
        assertThat(simulate(returnAt = 90, step = 940).last().verdict).isEqualTo("would_clear")
    }

    @Test fun matchedVelocityIntervalsDetermineDisplacement() {
        // Eight 1.05 s intervals at 0.245 m/s accumulate 2.058 m, not 1.96 m.
        val result = simulate(returnAt = 90, step = 1050, drift = .245).last()
        assertThat(result.verdict).isEqualTo("keep")
        assertThat(result.evidence).isEqualTo("fresh_evidence")
    }

    @Test fun recordingMarkersRecoverWithExactRelativeTimeAndManualTags() {
        val dir=folder.newFolder()
        val archive=FieldArchive(dir)
        val id=archive.begin(null,0,"mock",35)
        archive.mark(id, DriveMarker(1200,DriveEvent.PhoneMoved))
        File(dir,"$id/markers.ndjson").appendText("{")
        archive.append(id,listOf(reading(0,.0),reading(4,.0)))
        archive.recover()
        archive.annotate(id, placement = Placement.Hand)
        archive.annotate(id, label = TripLabel.FollowedRoute)
        val info=archive.list().single()
        assertThat(info.markerCount).isEqualTo(1)
        assertThat(info.gpsGaps).isEqualTo(1)
        assertThat(info.placement).isEqualTo(Placement.Hand)
        assertThat(info.label).isEqualTo(TripLabel.FollowedRoute)
        val bytes=ByteArrayOutputStream()
        archive.export(bytes)
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            val files=generateSequence { zip.nextEntry }.associate { it.name to String(zip.readBytes()) }
            assertThat(Json.decodeFromString<DriveMarker>(files.getValue("$id/markers.ndjson")))
                .isEqualTo(DriveMarker(1200, DriveEvent.PhoneMoved))
            assertThat(files.getValue("$id/meta.json")).contains("FollowedRoute")
        }
    }
}
