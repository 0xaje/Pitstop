package dev.pitstop.core

/**
 * A place Pitstop may show. Every field comes from a live Monid result (see [Source]); the model never
 * writes any of it. The model only refers to a stop by [id].
 */
data class Stop(
    val id: String,
    val name: String,
    val category: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    val distanceMeters: Double? = null,
    val etaMinutes: Double? = null,
    val rating: Double? = null,
    val ratingCount: Int? = null,
    /** A price exactly as the source printed it, for example "0.59 €/kWh" or "₦1,150/L". */
    val priceText: String? = null,
    val address: String? = null,
    val phone: String? = null,
    val openNow: Boolean? = null,
    /** Opening state exactly as the source wrote it, e.g. "Open · Closes 8:30 PM". */
    val hoursText: String? = null,
    /** "ahead", "to the side" or "behind": computed by the server from the car's heading while moving. */
    val direction: String? = null,
    /** Phrases from the place's own menu or reviews. StopDetail highlights must come from here. */
    val facts: List<String> = emptyList(),
    val source: Source,
)

/** Where a stop's data came from: the Monid provider and endpoint, what the call cost, and when. */
data class Source(
    val provider: String,
    val endpoint: String,
    val costUsd: Double? = null,
    val fetchedAtEpochMs: Long? = null,
    /** True only for the labelled offline sample used in tests and the no-key demo. */
    val sample: Boolean = false,
)

/** What the car is doing right now, and what the host allows. Read from the car, never from the model. */
data class DriveContext(
    val moving: Boolean,
    /** The host's list limit (ConstraintManager.CONTENT_LIMIT_TYPE_LIST). */
    val hostListLimit: Int = 6,
    /** The host's grid limit (ConstraintManager.CONTENT_LIMIT_TYPE_GRID). */
    val hostGridLimit: Int = 6,
) {
    /** Rows actually allowed: the host limit, and never more than [MOVING_ROW_CAP] while moving or [PARKED_ROW_CAP] parked. */
    val rowCap: Int get() = minOf(hostListLimit, if (moving) MOVING_ROW_CAP else PARKED_ROW_CAP).coerceAtLeast(1)
    val titleLimit: Int get() = if (moving) 30 else 48
    val reasonLimit: Int get() = if (moving) 28 else 60

    companion object {
        const val MOVING_ROW_CAP: Int = 5
        const val PARKED_ROW_CAP: Int = 8
    }
}

/** What a tap on a row does. Built by code from the stop's data, never from model text. */
sealed class RowAction {
    data class Navigate(val lat: Double, val lng: Double, val label: String) : RowAction()
    data class Call(val phone: String) : RowAction()
    data class Details(val stopId: String) : RowAction()
}

data class CarRow(
    val stopId: String,
    val title: String,
    /** At most two lines. Line one is always numbers from data; line two is the model's short reason. */
    val lines: List<String>,
    val action: RowAction,
    val source: Source,
    /** From data; the car app attaches it as a DistanceSpan so the host formats it in the driver's units. */
    val distanceMeters: Double? = null,
)

/** One screen, already shaped to a single Android Auto template. */
sealed class CarScreen {
    /** ListTemplate. [loading] while the answer is still streaming in. */
    data class StopListScreen(val title: String, val rows: List<CarRow>, val loading: Boolean) : CarScreen()

    /** PaneTemplate (parked only). */
    data class StopDetailScreen(
        val stop: Stop,
        val title: String,
        val lines: List<String>,
        val actions: List<RowAction>,
    ) : CarScreen()

    /** GridTemplate. */
    data class CategoriesScreen(val title: String, val kinds: List<String>) : CarScreen()

    /** MessageTemplate. */
    data class NoticeScreen(val title: String, val text: String) : CarScreen()

    /** Nothing placeable yet (the stream has only just started). */
    data object Waiting : CarScreen()
}

/** Every safety rule the compiler applies. Each decision it makes cites one of these. */
enum class Rule(val code: String, val summary: String) {
    ROW_CAP("R1", "Rows beyond what is safe for the driver are dropped"),
    UNKNOWN_STOP("R2", "A stop id that is not in the live data is dropped"),
    DIGITS_IN_MODEL_TEXT("R3", "Model-written text may not contain numbers; numbers come only from data"),
    TRIM("R4", "Text is cut to the length allowed for the current driving state"),
    PARKED_ONLY("R5", "Full detail panes are shown only while parked"),
    UNVERIFIED_FACT("R6", "A highlight that is not in the stop's own data is dropped"),
    UNKNOWN_COMPONENT("R7", "A component the car cannot place safely is dropped"),
    DUPLICATE_STOP("R8", "The same stop is shown once"),
    NOTHING_SAFE("R9", "With nothing safe to show, the driver gets a plain notice"),
    ACTION_FROM_DATA("R10", "Actions are built from data: no phone, no call; no location, no navigation"),
}

data class Decision(val rule: Rule, val target: String, val detail: String)

data class CompileResult(val screen: CarScreen, val decisions: List<Decision>)
