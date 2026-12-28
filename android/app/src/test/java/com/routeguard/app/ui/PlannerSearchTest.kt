package com.routeguard.app.ui

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.network.*
import io.mockk.coEvery
import io.mockk.mockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlannerSearchTest {
    @Test fun repeatedSearchPreservesPreparedPlanWhilePendingAndAfterFailure() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val repository = app.container.repository
        val response = CompletableDeferred<List<PlaceDto>>()
        mockkObject(repository) {
            coEvery { repository.searchPlaces(any()) } coAnswers { response.await() }
            val model = RouteGuardViewModel(app)
            val point = CoordinateDto(0.0, 0.0)
            val place = PlaceDto("test", LocalizedTextDto("Test"), location = point)
            val route = RouteDto(distanceMeters = 1, duration = "1s", polyline = EncodedPolylineDto("???A"))
            val prepared = PlannerState(
                origin = point, destination = place, waypoints = listOf(CoordinateDto(0.0, 0.01)),
                routes = listOf(route, route.copy(description = "Alternative")), selectedRouteIndex = 1,
            )
            // Seed a reviewed plan without requesting a location or computing routes.
            val field = model.javaClass.getDeclaredField("_planner").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (field.get(model) as MutableStateFlow<PlannerState>).value = prepared

            model.searchPlaces(place.displayName.text)
            assertThat(model.planner.value).isEqualTo(prepared.copy(searching = true))

            response.completeExceptionally(IOException("Offline"))
            shadowOf(Looper.getMainLooper()).idle()
            val failed = model.planner.value
            assertThat(failed.error).isNotNull()
            assertThat(failed.copy(error = null)).isEqualTo(prepared)

            // A caller with different text must invalidate the plan even without an edit callback.
            model.searchPlaces(place.displayName.text + " ")
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(model.planner.value.copy(error = null)).isEqualTo(PlannerState(origin = point))
        }
    }
}
