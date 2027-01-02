package com.wangzan101.mika.core.model.decision

import com.wangzan101.mika.core.agent.FakeModel
import com.wangzan101.mika.core.learn.replay.Route
import com.wangzan101.mika.core.learn.replay.RouteChoice
import com.wangzan101.mika.core.learn.replay.RouteMatcher
import com.wangzan101.mika.core.learn.replay.RouteStore
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FallbackDecisionModelTest {
    private val state = JsonPrimitive("Open notes")
    private val options = linkedMapOf("a" to "Option A", "b" to "Option B")

    @Test fun usesPrimaryWhenHealthyWithoutTouchingFallback() = runTest {
        var fallbackCalls = 0
        var onFallbackCalls = 0
        val model = FallbackDecisionModel(
            primary = DecisionModel { _, _, _, _ -> DecisionChoice("a", 0.95, 0.97, confidence = 0.92) },
            fallback = DecisionModel { _, _, _, _ ->
                fallbackCalls++
                DecisionChoice("b", 0.90, 0.90)
            },
            onFallback = { onFallbackCalls++ },
        )

        val result = model.choose(state, "Pick", options, "Applicable?")
        assertEquals(DecisionChoice("a", 0.95, 0.97, confidence = 0.92), result)
        assertEquals(0, fallbackCalls)
        assertEquals(0, onFallbackCalls)
    }

    @Test fun fallsBackOnDecisionErrorAndReportsToCallback() = runTest {
        val errors = mutableListOf<Throwable>()
        val model = FallbackDecisionModel(
            primary = DecisionModel { _, _, _, _ -> throw DecisionError.Http(503) },
            fallback = DecisionModel { _, _, _, _ -> DecisionChoice("a", 0.91, 0.93, confidence = 0.88) },
            onFallback = { errors += it },
        )

        val result = model.choose(state, "Pick", options, "Applicable?")
        assertEquals(DecisionChoice("a", 0.91, 0.93, confidence = 0.88), result)
        assertEquals(1, errors.size)
        assertTrue(errors.single() is DecisionError.Http)
    }

    @Test fun fallsBackOnModelErrorSuchAsModelNotAvailable() = runTest {
        val errors = mutableListOf<Throwable>()
        val model = FallbackDecisionModel(
            primary = DecisionModel { _, _, _, _ -> throw ModelError.ModelNotAvailable("gemini-decision-2") },
            fallback = DecisionModel { _, _, _, _ -> DecisionChoice("b", 0.92, 0.94, confidence = 0.89) },
            onFallback = { errors += it },
        )

        val result = model.choose(state, "Pick", options, "Applicable?")
        assertEquals(DecisionChoice("b", 0.92, 0.94, confidence = 0.89), result)
        assertEquals(1, errors.size)
        assertTrue(errors.single() is ModelError.ModelNotAvailable)
    }

    @Test fun propagatesDecisionErrorWhenBothPrimaryAndFallbackFail() = runTest {
        var callbackCount = 0
        val model = FallbackDecisionModel(
            primary = DecisionModel { _, _, _, _ -> throw DecisionError.Network() },
            fallback = DecisionModel { _, _, _, _ -> throw DecisionError.Http(500) },
            onFallback = { callbackCount++ },
        )

        try {
            model.choose(state, "Pick", options, null)
            fail("Expected DecisionError.Http")
        } catch (e: DecisionError.Http) {
            assertEquals(500, e.status)
        }
        assertEquals(1, callbackCount)
    }

    @Test fun neverSwallowsCancellationException() = runTest {
        var fallbackCalls = 0
        var onFallbackCalls = 0
        val model = FallbackDecisionModel(
            primary = DecisionModel { _, _, _, _ -> throw CancellationException("cancelled") },
            fallback = DecisionModel { _, _, _, _ ->
                fallbackCalls++
                DecisionChoice("a", 0.95, 0.95)
            },
            onFallback = { onFallbackCalls++ },
        )

        try {
            model.choose(state, "Pick", options, null)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
        }
        assertEquals(0, fallbackCalls)
        assertEquals(0, onFallbackCalls)
    }

    @Test fun routeMatcherUsesDecisionFallbackAndThenFallsBackToNoDecisionPathWhenBothFail() = runTest {
        val route = Route("m", "Write {1} in notes", 1, listOf("com.notes"), emptyMap(), emptyList(), lastUsedMs = 0)
        val goal = "Write buy milk in notes"
        val routes = object : RouteStore {
            override fun all() = listOf(route)
            override fun put(r: Route) {}
            override fun remove(id: String) {}
            override fun clear() {}
            override fun count() = 1
        }

        // Case 1: Decision 2 fails -> Decision 1 succeeds -> main text model never called
        val untouched = FakeModel()
        val decisionWithWorkingFallback = FallbackDecisionModel(
            primary = DecisionModel { _, _, _, _ -> throw DecisionError.Http(503) },
            fallback = DecisionModel { _, _, _, _ -> DecisionChoice("route_0", 0.94, 0.95, confidence = 0.90) },
        )
        val traces1 = mutableListOf<String>()
        val selected1 = RouteMatcher(untouched, routes, null, decisionWithWorkingFallback, traces1::add).choose(goal)
        assertEquals(RouteChoice(route, listOf("buy milk")), selected1)
        assertTrue(untouched.requests.isEmpty())
        assertEquals(listOf("selected"), traces1)

        // Case 2: Decision 2 and Decision 1 both fail -> RouteMatcher falls back to existing no-decision path
        val fallbackChat = FakeModel(ModelReply(listOf(Part.Text("""{"route": 1, "slots": ["buy milk"]}""")), StopReason.EndTurn, null))
        val bothFail = FallbackDecisionModel(
            primary = DecisionModel { _, _, _, _ -> throw DecisionError.Http(503) },
            fallback = DecisionModel { _, _, _, _ -> throw DecisionError.Network() },
        )
        val traces2 = mutableListOf<String>()
        val selected2 = RouteMatcher(fallbackChat, routes, null, bothFail, traces2::add).choose(goal)
        assertEquals(RouteChoice(route, listOf("buy milk")), selected2)
        assertEquals(1, fallbackChat.requests.size)
        assertEquals(listOf("fallback"), traces2)
    }
}
