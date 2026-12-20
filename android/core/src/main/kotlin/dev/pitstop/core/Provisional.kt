package dev.pitstop.core

/**
 * The list the car shows the moment live stops arrive, before the model has written anything.
 *
 * It is OpenUI Lang written by code (ids only, nearest or least-detour first, no model words) and goes
 * through the same parser and safety compiler as the model's answer, so every rule still applies.
 * The model's streamed screen replaces it once it has at least as many rows, or when it finishes.
 */
object Provisional {
    const val ROWS = 3

    fun program(title: String, stopIds: List<String>, rows: Int = ROWS): String {
        val ids = stopIds.take(rows)
        val t = title.replace("\\", "").replace("\"", "'")
        return "root = Screen(list)\nlist = StopList(\"$t\", [${ids.indices.joinToString(", ") { "r$it" }}])\n" +
            ids.mapIndexed { i, id -> "r$i = StopRow(\"$id\")" }.joinToString("\n") + "\n"
    }

    /** Should the model's partial screen replace the provisional one yet? */
    fun modelCaughtUp(model: CarScreen, provisional: CarScreen): Boolean {
        val shown = (provisional as? CarScreen.StopListScreen)?.rows?.size ?: return true
        return model is CarScreen.StopListScreen && model.rows.size >= shown
    }
}
