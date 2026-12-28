package com.routeguard.app.ui

import com.google.common.truth.Truth.assertThat
import com.routeguard.app.network.*
import org.junit.Test
import org.junit.Assert.assertThrows

class PlannerPolicyTest {
    @Test fun routePreviewRequiresTwoDistinctDecodedPositions() {
        for (invalid in listOf("", "_", "??", "????")) {
            assertThat(PlannerPolicy.hasRouteSegment(invalid)).isFalse()
        }
        assertThat(PlannerPolicy.hasRouteSegment("?????A")).isTrue()
    }

    @Test fun destinationEditsClearOldChoicesButRegistrationFreezesTheSelectedRoute() {
        val point = CoordinateDto(0.0, 0.0)
        val route = RouteDto(distanceMeters = 1, duration = "1s", polyline = EncodedPolylineDto("???A"))
        val place = PlaceDto("test", LocalizedTextDto("Test"), location = point)
        val state = PlannerState(origin = point, destination = place, waypoints = listOf(point),
            routes = listOf(route, route.copy(description = "Alternative")), placeResults = listOf(place),
            selectedRouteIndex = 1, loadingRoute = true)
        assertThat(state.clearDestination()).isEqualTo(PlannerState(origin = point))
        assertThat(state.selectRoute(0).selectedRouteIndex).isEqualTo(0)
        val pending = state.copy(loadingRoute = false, startingTrip = true)
        assertThat(pending.selectRoute(0)).isEqualTo(pending)
        assertThat(pending.clearDestination()).isEqualTo(pending)
    }

    @Test
    fun `setup is normalized before it is stored`() {
        val setup = PlannerPolicy.validateSetup("  Asha  ", " in ", "  Mehul ", " +919876543210 ")

        assertThat(setup.passengerName).isEqualTo("Asha")
        assertThat(setup.countryCode).isEqualTo("IN")
        assertThat(setup.contactName).isEqualTo("Mehul")
        assertThat(setup.contactPhone).isEqualTo("+919876543210")
    }

    @Test
    fun `setup rejects each missing identity field`() {
        val passengerError = assertThrows(IllegalArgumentException::class.java) {
            PlannerPolicy.validateSetup(" ", "IN", "Mehul", "+919876543210")
        }
        val contactError = assertThrows(IllegalArgumentException::class.java) {
            PlannerPolicy.validateSetup("Asha", "IN", " ", "+919876543210")
        }

        assertThat(passengerError).hasMessageThat().isEqualTo("Passenger name is required")
        assertThat(contactError).hasMessageThat().isEqualTo("Contact name is required")
    }

    @Test
    fun `setup rejects unsupported countries rather than guessing an emergency number`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            PlannerPolicy.validateSetup("Asha", "GB", "Mehul", "+447911123456")
        }

        assertThat(error).hasMessageThat().isEqualTo("Choose a supported emergency country")
    }

    @Test
    fun `setup enforces the name limits used when creating a trip`() {
        val limit = "a".repeat(80)
        assertThat(PlannerPolicy.validateSetup(limit, "US", limit, "+14155552671").passengerName).isEqualTo(limit)
        assertThrows(IllegalArgumentException::class.java) {
            PlannerPolicy.validateSetup(limit + "a", "US", "Contact", "+14155552671")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PlannerPolicy.validateSetup("Passenger", "US", limit + "a", "+14155552671")
        }
    }

    @Test
    fun `setup accepts E164 boundary lengths and rejects unsafe phone formats`() {
        assertThat(PlannerPolicy.validateSetup("A", "US", "B", "+12345678").contactPhone).isEqualTo("+12345678")
        assertThat(PlannerPolicy.validateSetup("A", "US", "B", "+123456789012345").contactPhone)
            .isEqualTo("+123456789012345")

        listOf("12345678", "+012345678", "+1234567", "+1234567890123456", "+1 415 555 2671").forEach { phone ->
            assertThrows(IllegalArgumentException::class.java) {
                PlannerPolicy.validateSetup("A", "US", "B", phone)
            }
        }
    }

    @Test
    fun `waypoints require a destination and stop at Google limit`() {
        assertThat(PlannerPolicy.canAddWaypoint(hasDestination = false, waypointCount = 0)).isFalse()
        assertThat(PlannerPolicy.canAddWaypoint(hasDestination = true, waypointCount = 0)).isTrue()
        assertThat(PlannerPolicy.canAddWaypoint(hasDestination = true, waypointCount = 9)).isTrue()
        assertThat(PlannerPolicy.canAddWaypoint(hasDestination = true, waypointCount = 10)).isFalse()
        assertThat(PlannerPolicy.canAddWaypoint(hasDestination = true, waypointCount = -1)).isFalse()
    }

    @Test
    fun `route selection checks empty negative and upper boundaries`() {
        assertThat(PlannerPolicy.isRouteSelectionValid(0, routeCount = 0)).isFalse()
        assertThat(PlannerPolicy.isRouteSelectionValid(-1, routeCount = 3)).isFalse()
        assertThat(PlannerPolicy.isRouteSelectionValid(0, routeCount = 3)).isTrue()
        assertThat(PlannerPolicy.isRouteSelectionValid(2, routeCount = 3)).isTrue()
        assertThat(PlannerPolicy.isRouteSelectionValid(3, routeCount = 3)).isFalse()
    }

    @Test
    fun `Google duration parsing handles whole fractional and malformed values`() {
        assertThat(PlannerPolicy.durationSeconds("125s")).isEqualTo(125)
        assertThat(PlannerPolicy.durationSeconds("125.4s")).isEqualTo(125)
        assertThat(PlannerPolicy.durationSeconds("125.5s")).isEqualTo(126)
        assertThat(PlannerPolicy.durationSeconds("0s")).isEqualTo(0)
        assertThat(PlannerPolicy.durationSeconds("125")).isEqualTo(0)
        assertThat(PlannerPolicy.durationSeconds("-1s")).isEqualTo(0)
        assertThat(PlannerPolicy.durationSeconds("NaNs")).isEqualTo(0)
        assertThat(PlannerPolicy.durationSeconds("Infinitys")).isEqualTo(0)
    }
}
