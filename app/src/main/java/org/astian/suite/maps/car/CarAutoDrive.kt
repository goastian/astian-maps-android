package org.astian.suite.maps.car

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.core.nav.NavSession

internal class CarAutoDrive(
    scope: CoroutineScope,
    navigation: StateFlow<NavSession.State>,
    simulate: suspend (Route, Double) -> Unit,
    onSimulationChanged: (Boolean) -> Unit,
) {
    private val autoDrive = MutableStateFlow(false)
    val enabled: Boolean get() = autoDrive.value
    var simulating = false
        private set

    private val job = scope.launch {
        combine(autoDrive, navigation.map { state ->
            state.route?.takeIf { state.navigating && !state.arrived }
        }.distinctUntilChanged { old, new -> old === new }) { enabled, route ->
            route?.takeIf { enabled }
        }.distinctUntilChanged { old, new -> old === new }.collectLatest { route ->
            if (route == null) return@collectLatest
            simulating = true
            onSimulationChanged(true)
            try {
                simulate(route, navigation.value.nav.traveledM)
            } finally {
                simulating = false
                onSimulationChanged(false)
            }
        }
    }

    fun enable() { autoDrive.value = true }

    fun close() {
        autoDrive.value = false
        job.cancel()
    }
}
