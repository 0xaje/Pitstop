package dev.pitstop.core

import com.openui.lang.EvaluationContext
import com.openui.lang.Library
import com.openui.lang.OpenUIError
import com.openui.lang.StreamParser

/**
 * One answer as it streams in: feeds the model's OpenUI Lang chunks to the official streaming parser
 * and compiles the current tree for the car after every chunk. The app decides how often to redraw.
 */
class AnswerSession(library: Library, stops: Map<String, Stop>) {
    private val parser: StreamParser = library.stream()
    private val compiler = SafetyCompiler(stops)
    private val errors = ArrayList<OpenUIError>()
    private var text = StringBuilder()

    /** All OpenUI Lang received so far. */
    val source: String get() = text.toString()

    /** Parser and runtime errors seen so far (reported, never shown to the driver as-is). */
    val parseErrors: List<OpenUIError> get() = errors

    fun push(chunk: String, ctx: DriveContext): CompileResult {
        text.append(chunk)
        return compile(parser.push(chunk), ctx, streaming = true)
    }

    fun finish(ctx: DriveContext): CompileResult = compile(parser.finish(), ctx, streaming = false)

    /** Recompile what has arrived for a new driving state (for example the car just stopped). */
    fun recompile(ctx: DriveContext, complete: Boolean): CompileResult =
        compile(if (complete) parser.finish() else parser.result, ctx, streaming = !complete)

    private fun compile(result: com.openui.lang.ParseResult, ctx: DriveContext, streaming: Boolean): CompileResult {
        errors.clear()
        errors += result.meta.errors
        val root = result.evaluateRoot(EvaluationContext(reportError = { errors += it }))
        return compiler.compile(root, ctx, streaming)
    }
}

object PitstopLibrary {
    /** Loads the LibrarySpec the server exports (shared/pitstop.spec.json) into the official parser. */
    fun fromJson(json: String): Library = Library.fromJson(json)
}
