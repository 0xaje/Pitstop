package dev.pitstop.core

import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIElement
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The driver-safety compiler: turns the model's OpenUI element tree into exactly one Android Auto
 * screen. Deterministic code, never the model, decides what may appear. Every change it makes to the
 * model's answer is recorded as a [Decision] citing a [Rule], so the result can be explained.
 *
 * Inputs: the evaluated OpenUI root (from com.openui:openui-lang), the live stops the server sent,
 * and the car's [DriveContext]. Output: a [CarScreen] plus its decisions.
 */
class SafetyCompiler(private val stops: Map<String, Stop>) {

    fun compile(root: OpenUIElement?, ctx: DriveContext, streaming: Boolean): CompileResult {
        val log = ArrayList<Decision>()
        if (root == null) return CompileResult(CarScreen.Waiting, log)
        val answer = if (root.typeName == "Screen") root.props.element("answer") else root
        if (answer == null) return CompileResult(CarScreen.Waiting, log)
        val screen = when (answer.typeName) {
            "StopList" -> stopList(answer, ctx, streaming, log)
            "StopDetail" -> stopDetail(answer, ctx, streaming, log)
            "Categories" -> categories(answer, ctx, log)
            "Notice" -> notice(answer, ctx, log)
            else -> {
                log += Decision(Rule.UNKNOWN_COMPONENT, answer.typeName, "Not one of the car's templates")
                null
            }
        } ?: if (streaming) CarScreen.Waiting else nothingSafe(log)
        return CompileResult(screen, log)
    }

    // ── StopList → ListTemplate ──────────────────────────────────────────────────────────────

    private fun stopList(e: OpenUIElement, ctx: DriveContext, streaming: Boolean, log: MutableList<Decision>): CarScreen? {
        val title = modelText(e.props.string("title"), "list title", ctx.titleLimit, log) ?: "Stops nearby"
        val rows = ArrayList<CarRow>()
        val seen = HashSet<String>()
        for (item in e.props.array("rows")) {
            val row = item as? OpenUIElement ?: continue // not streamed in yet
            if (row.typeName != "StopRow") {
                log += Decision(Rule.UNKNOWN_COMPONENT, row.typeName, "Only StopRow belongs in a list")
                continue
            }
            val id = row.props.string("stop") ?: continue
            val stop = stops[id]
            if (stop == null) {
                if (!row.partial) log += Decision(Rule.UNKNOWN_STOP, id, "Not in the live data: the model may not invent stops")
                continue
            }
            if (!seen.add(id)) {
                log += Decision(Rule.DUPLICATE_STOP, id, "Already listed")
                continue
            }
            if (rows.size >= ctx.rowCap) {
                log += Decision(
                    Rule.ROW_CAP, id,
                    "Row ${rows.size + 1} dropped: ${if (ctx.moving) "moving" else "parked"} limit is ${ctx.rowCap}",
                )
                continue
            }
            val reason = modelText(row.props.string("reason"), "reason for $id", ctx.reasonLimit, log)
            val action = action(stop, row.props.string("primary"), log)
            rows += CarRow(stop.id, trim(stop.name, ctx.titleLimit), listOfNotNull(dataLine(stop), reason), action, stop.source, stop.distanceMeters)
        }
        if (rows.isEmpty() && !streaming) return null
        return CarScreen.StopListScreen(title, rows, loading = streaming)
    }

    // ── StopDetail → PaneTemplate (parked) ───────────────────────────────────────────────────

    /** A detail screen the driver opened by tapping a row (no model text involved). */
    fun detailFor(stopId: String, ctx: DriveContext): CompileResult {
        val log = ArrayList<Decision>()
        val stop = stops[stopId] ?: return CompileResult(nothingSafe(log), log)
        return CompileResult(detail(stop, emptyList(), ctx, streaming = false, log), log)
    }

    private fun stopDetail(e: OpenUIElement, ctx: DriveContext, streaming: Boolean, log: MutableList<Decision>): CarScreen? {
        val id = e.props.string("stop") ?: return null
        val stop = stops[id] ?: run {
            if (!e.partial) log += Decision(Rule.UNKNOWN_STOP, id, "Not in the live data: the model may not invent stops")
            return null
        }
        return detail(stop, e.props.array("highlights").mapNotNull { it.stringOrNull() }, ctx, streaming, log)
    }

    private fun detail(stop: Stop, highlights: List<String>, ctx: DriveContext, streaming: Boolean, log: MutableList<Decision>): CarScreen {
        val id = stop.id
        val navigate = action(stop, "navigate", log)
        if (ctx.moving) {
            log += Decision(Rule.PARKED_ONLY, id, "Moving: detail replaced by one row. Park to see the full detail")
            val row = CarRow(stop.id, trim(stop.name, ctx.titleLimit), listOfNotNull(dataLine(stop), "Park to see details"), navigate, stop.source, stop.distanceMeters)
            return CarScreen.StopListScreen(trim(stop.name, ctx.titleLimit), listOf(row), loading = streaming)
        }
        val lines = ArrayList<String>()
        dataLine(stop)?.let(lines::add)
        stop.address?.let(lines::add)
        stop.priceText?.let { lines += "Price: $it" }
        if (highlights.isEmpty()) stop.facts.take(2).forEach { lines += trim(it, 60) }
        for (h in highlights) {
            val verified = stop.facts.any { fact -> fact.contains(h.trim(), ignoreCase = true) || h.contains(fact, ignoreCase = true) }
            if (!verified) {
                log += Decision(Rule.UNVERIFIED_FACT, id, "\"${trim(h, 40)}\" is not in this stop's data")
                continue
            }
            lines += trim(h, 60)
        }
        val actions = buildList {
            add(navigate)
            if (stop.phone != null) add(RowAction.Call(stop.phone))
        }.distinct()
        return CarScreen.StopDetailScreen(stop, trim(stop.name, ctx.titleLimit), lines.take(PANE_ROW_LIMIT), actions)
    }

    // ── Categories → GridTemplate ────────────────────────────────────────────────────────────

    private fun categories(e: OpenUIElement, ctx: DriveContext, log: MutableList<Decision>): CarScreen? {
        val title = modelText(e.props.string("title"), "grid title", ctx.titleLimit, log) ?: "Where to stop?"
        val kinds = e.props.array("items")
            .mapNotNull { (it as? OpenUIElement)?.takeIf { c -> c.typeName == "Category" }?.props?.string("kind") }
            .filter { it in CATEGORY_KINDS }
            .distinct()
        val capped = kinds.take(ctx.hostGridLimit)
        if (kinds.size > capped.size) log += Decision(Rule.ROW_CAP, "grid", "${kinds.size - capped.size} tiles over the host grid limit")
        if (capped.isEmpty()) return null
        return CarScreen.CategoriesScreen(title, capped)
    }

    // ── Notice → MessageTemplate ─────────────────────────────────────────────────────────────

    private fun notice(e: OpenUIElement, ctx: DriveContext, log: MutableList<Decision>): CarScreen? {
        val title = modelText(e.props.string("title"), "notice title", ctx.titleLimit, log) ?: "Pitstop"
        val text = modelText(e.props.string("text"), "notice text", if (ctx.moving) 90 else 200, log) ?: return null
        return CarScreen.NoticeScreen(title, text)
    }

    private fun nothingSafe(log: MutableList<Decision>): CarScreen {
        log += Decision(Rule.NOTHING_SAFE, "screen", "No part of the answer could be shown safely")
        return CarScreen.NoticeScreen("No safe answer", "Pitstop couldn't build a safe screen for that. Try again when parked.")
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────────────────

    /** Model-written text: no digits allowed (numbers only come from data), trimmed to the limit. */
    private fun modelText(raw: String?, what: String, limit: Int, log: MutableList<Decision>): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (text.any { it.isDigit() }) {
            log += Decision(Rule.DIGITS_IN_MODEL_TEXT, what, "\"${trim(text, 40)}\" dropped")
            return null
        }
        if (text.length > limit) {
            log += Decision(Rule.TRIM, what, "Cut from ${text.length} to $limit characters")
            return trim(text, limit)
        }
        return text
    }

    private fun action(stop: Stop, primary: String?, log: MutableList<Decision>): RowAction {
        val navigate = if (stop.lat != null && stop.lng != null) RowAction.Navigate(stop.lat, stop.lng, stop.name) else null
        return when (primary) {
            "call" -> stop.phone?.let { RowAction.Call(it) } ?: run {
                log += Decision(Rule.ACTION_FROM_DATA, stop.id, "No phone number in the data: tap navigates instead")
                navigate ?: RowAction.Details(stop.id)
            }
            "details" -> RowAction.Details(stop.id)
            else -> navigate ?: run {
                log += Decision(Rule.ACTION_FROM_DATA, stop.id, "No location in the data: tap opens details instead")
                RowAction.Details(stop.id)
            }
        }
    }

    companion object {
        val CATEGORY_KINDS: Set<String> = setOf("food", "coffee", "charge", "fuel", "rest", "groceries")
        const val PANE_ROW_LIMIT: Int = 4

        /** Line one of a row: numbers, all from the stop's data, formatted by code. */
        fun dataLine(stop: Stop): String? {
            val parts = ArrayList<String>()
            stop.etaMinutes?.let { parts += "${it.roundToInt().coerceAtLeast(1)} min" }
            stop.distanceMeters?.let { parts += formatDistance(it) }
            stop.direction?.let { parts += it }
            stop.rating?.let { r ->
                parts += "★" + String.format(Locale.ROOT, "%.1f", r) + (stop.ratingCount?.let { " ($it)" } ?: "")
            }
            stop.priceText?.let { parts += it }
            // "Open · Closes 8:30 PM" → "Closes 8:30 PM"; "Open 24 hours" stays as it is.
            val hours = stop.hoursText?.let { h -> if ("·" in h) h.substringAfter("·").trim() else h.trim() }?.takeIf { it.isNotEmpty() }
            when {
                stop.openNow == false -> parts += (hours?.let { "Closed · $it" } ?: "closed now")
                hours != null -> parts += hours
            }
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        }

        fun formatDistance(m: Double): String =
            if (m < 1000) "${(m / 10).roundToInt() * 10} m" else String.format(Locale.ROOT, "%.1f km", m / 1000)

        fun trim(s: String, limit: Int): String = if (s.length <= limit) s else s.take(limit - 1).trimEnd() + "…"
    }
}

// ── OpenUI value access ──────────────────────────────────────────────────────────────────────

internal fun OpenUIObject.string(key: String): String? = this[key]?.stringOrNull()

internal fun OpenUIObject.element(key: String): OpenUIElement? = this[key] as? OpenUIElement

internal fun OpenUIObject.array(key: String): List<OpenUIValue> = (this[key] as? OpenUIArray)?.items ?: emptyList()
