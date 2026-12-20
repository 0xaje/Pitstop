package dev.pitstop.app

import android.content.Intent
import android.net.Uri
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarLocation
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Metadata
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ListTemplate
import android.text.SpannableString
import android.text.Spanned
import dev.pitstop.core.SafetyCompiler
import androidx.core.graphics.drawable.IconCompat
import dev.pitstop.core.CarScreen
import dev.pitstop.core.RowAction

/** Turns one compiled [CarScreen] into the matching Android Auto template. No decisions are made here. */
class Templates(private val car: CarContext, private val onDetails: (String) -> Unit, private val onAsk: (String) -> Unit) {

    fun render(screen: CarScreen, retry: () -> Unit, progress: String = "Finding stops…"): Template = when (screen) {
        is CarScreen.Waiting -> PlaceListMapTemplate.Builder()
            .setTitle(progress)
            .setHeaderAction(Action.BACK)
            .setLoading(true)
            .build()

        is CarScreen.StopListScreen -> stopList(screen)

        is CarScreen.StopDetailScreen -> {
            val pane = Pane.Builder()
            screen.lines.forEachIndexed { i, line ->
                pane.addRow(Row.Builder().setTitle(if (i == 0) line else line).build())
            }
            if (screen.lines.isEmpty()) pane.addRow(Row.Builder().setTitle(screen.stop.name).build())
            pane.addRow(Row.Builder().setTitle(sourceLine(screen.stop.source)).build())
            screen.actions.take(2).forEachIndexed { i, a ->
                pane.addAction(
                    Action.Builder()
                        .setTitle(actionTitle(a))
                        .apply { if (i == 0) setBackgroundColor(CarColor.PRIMARY) }
                        .setOnClickListener { run(a) }
                        .build(),
                )
            }
            PaneTemplate.Builder(pane.build()).setTitle(screen.title).setHeaderAction(Action.BACK).build()
        }

        is CarScreen.CategoriesScreen -> categories(screen.title, screen.kinds, Action.BACK, null)

        is CarScreen.NoticeScreen -> MessageTemplate.Builder(screen.text)
            .setTitle(screen.title)
            .setHeaderAction(Action.BACK)
            .addAction(Action.Builder().setTitle("Try again").setOnClickListener(retry).build())
            .build()
    }

    fun failure(message: String, retry: () -> Unit, code: String? = null, allowLocation: (() -> Unit)? = null): Template {
        val b = MessageTemplate.Builder(message)
            .setTitle(FAILURE_TITLES[code] ?: "Pitstop can't answer")
            .setHeaderAction(Action.BACK)
            .setIcon(icon(R.drawable.ic_pitstop))
        // Retrying can't fix a refused key, an empty wallet or a missing location permission.
        if (code == "NO_LOCATION" && allowLocation != null) {
            b.addAction(Action.Builder().setTitle("Allow location").setBackgroundColor(CarColor.PRIMARY).setOnClickListener(allowLocation).build())
        }
        if (code !in NO_RETRY) {
            b.addAction(Action.Builder().setTitle("Try again").setBackgroundColor(CarColor.PRIMARY).setOnClickListener(retry).build())
        }
        return b.build()
    }

    fun categories(title: String, kinds: List<String>, header: Action, strip: ActionStrip?): Template {
        val items = ItemList.Builder()
        for (kind in kinds) {
            val c = CATEGORIES[kind] ?: continue
            items.addItem(
                GridItem.Builder()
                    .setTitle(c.label)
                    .setImage(icon(c.icon), GridItem.IMAGE_TYPE_ICON)
                    .setOnClickListener { onAsk(c.query) }
                    .build(),
            )
        }
        return GridTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(header)
            .setSingleList(items.build())
            .apply { strip?.let(::setActionStrip) }
            .build()
    }

    private fun stopList(s: CarScreen.StopListScreen): Template {
        val sample = s.rows.any { it.source.sample }
        val title = (if (sample) "Sample data · " else "") + s.title
        val b = PlaceListMapTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK)
        if (s.rows.isEmpty()) return b.setLoading(true).setCurrentLocationEnabled(locationAllowed()).build()
        // The map list needs every row's distance as a DistanceSpan; a stop without a position gets a plain list.
        if (s.rows.any { it.distanceMeters == null }) return plainList(title, s)
        val list = ItemList.Builder()
        s.rows.forEachIndexed { i, row ->
            val r = Row.Builder().setTitle(row.title)
            row.lines.take(2).forEachIndexed { j, line -> if (j == 0) r.addText(withDistance(line, row.distanceMeters!!)) else r.addText(line) }
            (row.action as? RowAction.Navigate)?.let { nav ->
                r.setMetadata(
                    Metadata.Builder().setPlace(
                        Place.Builder(CarLocation.create(nav.lat, nav.lng))
                            .setMarker(PlaceMarker.Builder().setLabel("${i + 1}").build())
                            .build(),
                    ).build(),
                )
            }
            r.setOnClickListener {
                // A tap on the row opens its detail; the detail screen offers navigate/call.
                onDetails(row.stopId)
            }
            list.addItem(r.build())
        }
        b.setItemList(list.build()).setCurrentLocationEnabled(locationAllowed())
        // While the answer is still streaming, say so; once done, the strip goes away.
        if (s.loading) {
            b.setActionStrip(ActionStrip.Builder().addAction(Action.Builder().setTitle("Writing…").setOnClickListener { }.build()).build())
        }
        return b.build()
    }

    /** A detail pane cut down for driving: the data line, "Park to see details", and Navigate. */
    fun movingDetail(row: dev.pitstop.core.CarRow): Template {
        val pane = Pane.Builder()
        row.lines.forEach { pane.addRow(Row.Builder().setTitle(it).build()) }
        pane.addAction(
            Action.Builder().setTitle(actionTitle(row.action)).setBackgroundColor(CarColor.PRIMARY).setOnClickListener { run(row.action) }.build(),
        )
        return PaneTemplate.Builder(pane.build()).setTitle(row.title).setHeaderAction(Action.BACK).build()
    }

    private fun plainList(title: String, s: CarScreen.StopListScreen): Template {
        val list = ItemList.Builder()
        for (row in s.rows) {
            val r = Row.Builder().setTitle(row.title).setOnClickListener { onDetails(row.stopId) }
            row.lines.take(2).forEach { r.addText(it) }
            list.addItem(r.build())
        }
        return ListTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }

    /** Replaces the distance text in the data line with a DistanceSpan carrying the same value. */
    private fun withDistance(line: String, meters: Double): CharSequence {
        val text = SafetyCompiler.formatDistance(meters)
        val rest = line.split(" · ").filter { it != text }.joinToString(" · ")
        val s = SpannableString(if (rest.isEmpty()) " " else " · $rest")
        val d = if (meters < 1000) Distance.create(meters, Distance.UNIT_METERS) else Distance.create(meters / 1000, Distance.UNIT_KILOMETERS)
        s.setSpan(DistanceSpan.create(d), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return s
    }

    fun run(a: RowAction) {
        when (a) {
            is RowAction.Navigate -> {
                val label = Uri.encode(a.label)
                start(Intent(CarContext.ACTION_NAVIGATE, Uri.parse("geo:0,0?q=${a.lat},${a.lng}($label)")), "Navigate to ${a.label}")
            }
            is RowAction.Call -> start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(a.phone)}")), "Call ${a.phone}")
            is RowAction.Details -> onDetails(a.stopId)
        }
    }

    private fun start(intent: Intent, what: String) {
        Pitstop.record(Pitstop.Kind.CAR, what)
        runCatching { car.startCarApp(intent) }.onFailure {
            CarToast.makeText(car, "No app on this car can do that", CarToast.LENGTH_LONG).show()
            Pitstop.record(Pitstop.Kind.ERROR, "$what failed: ${it.message}")
        }
    }

    private fun actionTitle(a: RowAction) = when (a) {
        is RowAction.Navigate -> "Navigate"
        is RowAction.Call -> "Call"
        is RowAction.Details -> "Details"
    }

    private fun sourceLine(s: dev.pitstop.core.Source): String =
        if (s.sample) "Sample data (offline demo), not live" else "Live data via Monid · ${s.provider}"

    private fun locationAllowed() =
        car.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun icon(res: Int): CarIcon = CarIcon.Builder(IconCompat.createWithResource(car, res)).build()

    data class Category(val label: String, val icon: Int, val query: String)

    companion object {
        /** What the car's title says for each failure the server or the phone can report. */
        val FAILURE_TITLES = mapOf(
            "OFFLINE" to "Can't reach Pitstop",
            "NO_LOCATION" to "Location is off",
            "NETWORK" to "Live maps unreachable",
            "TIMEOUT" to "Search took too long",
            "RATE_LIMITED" to "Too many searches",
            "BUDGET" to "Over the search budget",
            "MAX_COST_EXCEEDED" to "Over the search budget",
            "INSUFFICIENT_BALANCE" to "Live data unavailable",
            "UNAUTHORIZED" to "Live data unavailable",
            "FORBIDDEN" to "Live data unavailable",
            "NO_TOOL" to "Live maps unavailable",
            "EMPTY" to "No answer",
        )
        val NO_RETRY = setOf("NO_LOCATION", "INSUFFICIENT_BALANCE", "UNAUTHORIZED", "FORBIDDEN", "BUDGET", "MAX_COST_EXCEEDED")

        val CATEGORIES: Map<String, Category> = linkedMapOf(
            "food" to Category("Food", R.drawable.ic_food, "Somewhere good to eat nearby"),
            "coffee" to Category("Coffee", R.drawable.ic_coffee, "Good coffee nearby"),
            "charge" to Category("Charge", R.drawable.ic_charge, "EV charging nearby"),
            "fuel" to Category("Fuel", R.drawable.ic_fuel, "A fuel station nearby"),
            "rest" to Category("Rest", R.drawable.ic_rest, "Somewhere to rest and use a restroom"),
            "groceries" to Category("Groceries", R.drawable.ic_groceries, "A grocery store nearby"),
        )
    }
}
