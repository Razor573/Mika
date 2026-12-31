package com.wangzan101.mika.core.model.decision

import com.wangzan101.mika.core.model.ModelError
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement

/**
 * Wraps a primary [DecisionModel] with a fallback [DecisionModel] (for example, `gemini-decision-2`
 * falling back to `gemini-decision-1`). Falls back on [DecisionError] and [ModelError] (never
 * swallowing [CancellationException]); if both fail, propagates the error so callers such as
 * `RouteMatcher` and `CallPlanner` cleanly fall back to the no-decision path.
 */
class FallbackDecisionModel(
    private val primary: DecisionModel,
    private val fallback: DecisionModel,
    private val onFallback: (Throwable) -> Unit = {},
) : DecisionModel {
    override suspend fun choose(
        state: JsonElement,
        instructions: String,
        options: Map<String, String>,
        applicability: String?,
    ): DecisionChoice = try {
        primary.choose(state, instructions, options, applicability)
    } catch (e: CancellationException) {
        throw e
    } catch (e: DecisionError) {
        runCatching { onFallback(e) }
        fallback.choose(state, instructions, options, applicability)
    } catch (e: ModelError) {
        runCatching { onFallback(e) }
        fallback.choose(state, instructions, options, applicability)
    }
}
