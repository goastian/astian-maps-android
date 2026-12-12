package org.astian.suite.maps.car.screen

import android.content.Context
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.astian.suite.maps.R
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.offline.OfflinePart
import org.astian.suite.maps.offline.TripComponent
import org.astian.suite.maps.offline.TripCoverage
import org.astian.suite.maps.offline.TripPlan
import org.astian.suite.maps.offline.TripPreparation
import org.astian.suite.maps.offline.detail
import org.astian.suite.maps.offline.label
import org.astian.suite.maps.offline.spaceLabel
import org.astian.suite.maps.offline.title

internal class TripPreparationCarScreen(
    carContext: CarContext,
    private val preparation: TripPreparation,
    private val route: Route,
    private val onStart: () -> Unit,
) : Screen(carContext) {
    private var plan: TripPlan? = null
    private var downloadJob: Job? = null
    private var status: Int? = null

    init {
        lifecycleScope.launch {
            plan = preparation.check(route)
            invalidate()
        }
    }

    override fun onGetTemplate(): PaneTemplate =
        tripPreparationTemplate(carContext, plan, status, route.offline, ::download) {
            downloadJob?.cancel()
            onStart()
        }

    private fun download() {
        val current = plan ?: return
        if (downloadJob?.isActive == true) return
        downloadJob = lifecycleScope.launch {
            status = R.string.offline_trip_downloading
            invalidate()
            val downloaded = preparation.download(current)
            plan = preparation.check(route)
            status = if (downloaded) null else R.string.offline_trip_download_failed
            invalidate()
        }
    }
}

internal fun tripPreparationTemplate(
    context: Context,
    plan: TripPlan?,
    status: Int?,
    offlineRoute: Boolean,
    onDownload: () -> Unit,
    onStart: () -> Unit,
): PaneTemplate {
    val pane = Pane.Builder()
    val summary = Row.Builder().setTitle(context.getString(R.string.offline_trip_coverage))
    if (plan == null) {
        summary.addText(context.getString(R.string.offline_trip_checking))
    } else {
        summary.addText(context.getString(R.string.offline_trip_component, context.getString(plan.coverage.label()), plan.spaceLabel(context)))
        val message = status ?: when {
            !plan.hasSpace && plan.hasDownloads -> R.string.offline_trip_storage_low
            plan.components.any { it.hasUncoveredSegments } -> R.string.offline_trip_uncovered
            else -> null
        }
        message?.let { summary.addText(context.getString(it)) }
    }
    pane.addRow(summary.build())
    val components = plan?.components ?: listOf(OfflinePart.MAP, OfflinePart.ROUTING, OfflinePart.GLYPHS)
        .map { TripComponent(it, TripCoverage.NONE) }
    components.forEach {
        val row = Row.Builder().setTitle(context.getString(it.title()))
        if (plan != null) row.addText(it.detail(context))
        pane.addRow(row.build())
    }
    val startTitle = if (plan?.coverage == TripCoverage.FULL || offlineRoute) R.string.car_go
    else R.string.offline_trip_continue_online
    pane.addAction(Action.Builder().setTitle(context.getString(startTitle)).setFlags(Action.FLAG_PRIMARY)
        .setOnClickListener(onStart).build())
    if (plan?.hasDownloads == true && plan.hasSpace && status != R.string.offline_trip_downloading) {
        pane.addAction(Action.Builder().setTitle(context.getString(R.string.offline_trip_car_download))
            .setOnClickListener(ParkedOnlyOnClickListener.create(onDownload)).build())
    }
    return PaneTemplate.Builder(pane.build())
        .setTitle(context.getString(R.string.offline_trip_title))
        .setHeaderAction(Action.BACK)
        .build()
}
