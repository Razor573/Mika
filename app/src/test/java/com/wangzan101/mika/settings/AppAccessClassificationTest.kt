package com.wangzan101.mika.settings

import com.wangzan101.mika.core.device.access.AppCategory
import com.wangzan101.mika.core.device.access.AppClassification
import com.wangzan101.mika.core.device.access.AppClassifier
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.settings.ui.recommendedApps
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppAccessClassificationTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "app-access.json")
    private val bank = "com.example.bank" to "Fixture Bank"
    private val notes = "com.example.notes" to "Fixture Notes"
    private val bankReply = """[{"package":"${bank.first}","category":"Finance","reason":"Payments"}]"""
    private val notesReply = """[{"package":"${notes.first}","category":"Productivity","reason":"Notes"}]"""

    @Test fun refreshRetriesAfterTemporaryModelFailure() = runTest {
        val failed = FixtureModel { throw ModelError.Server(503) }
        refresh(AppAccessStore(file), listOf(bank), failed)
        assertEquals(listOf(listOf(bank.first)), failed.requests)
        assertFalse(file.exists())

        val reopened = AppAccessStore(file)
        val recovered = FixtureModel { bankReply }
        refresh(reopened, listOf(bank), recovered)
        assertEquals(listOf(listOf(bank.first)), recovered.requests)
        assertEquals(AppClassification(AppCategory.Finance, "Payments"), reopened.current().classifications[bank.first])
        assertEquals(listOf(bank), recommendedApps(listOf(bank), reopened.current()))
    }

    @Test fun refreshRetriesOnlyThePackageOmittedByTheModel() = runTest {
        val apps = listOf(bank, notes)
        val store = AppAccessStore(file)
        val partial = FixtureModel { bankReply }
        refresh(store, apps, partial)
        assertEquals(listOf(listOf(bank.first, notes.first)), partial.requests)
        assertEquals(listOf(bank), recommendedApps(apps, store.current()))

        val reopened = AppAccessStore(file)
        assertFalse(notes.first in reopened.current().classifications)
        val recovered = FixtureModel { notesReply }
        refresh(reopened, apps, recovered)
        assertEquals(listOf(listOf(notes.first)), recovered.requests)
        assertEquals(AppClassification(AppCategory.Productivity, "Notes"), reopened.current().classifications[notes.first])
        assertEquals(AppClassification(AppCategory.Finance, "Payments"), reopened.current().classifications[bank.first])
        assertEquals(listOf(bank), recommendedApps(apps, reopened.current()))
    }

    @Test fun refreshRetriesOnlyPackagesWithInvalidCategories() = runTest {
        val weather = "com.example.weather" to "Fixture Weather"
        val apps = listOf(bank, notes, weather)
        val partial = FixtureModel {
            """[
                {"package":"${bank.first}","category":"Finance","reason":"Payments"},
                {"package":"${notes.first}","reason":"Notes"},
                {"package":"${weather.first}","category":"Productivty"}
            ]"""
        }
        refresh(AppAccessStore(file), apps, partial)
        assertEquals(listOf(apps.map { it.first }), partial.requests)

        val reopened = AppAccessStore(file)
        val firstClassifications = reopened.current().classifications
        val recovered = FixtureModel {
            """[
                {"package":"${notes.first}","category":"Productivity","reason":"Notes"},
                {"package":"${weather.first}","category":"Other","reason":"Weather"}
            ]"""
        }
        refresh(reopened, apps, recovered)

        assertEquals(listOf(listOf(notes.first, weather.first)), recovered.requests)
        assertEquals(mapOf(bank.first to AppClassification(AppCategory.Finance, "Payments")), firstClassifications)
        assertEquals(firstClassifications + mapOf(
            notes.first to AppClassification(AppCategory.Productivity, "Notes"),
            weather.first to AppClassification(AppCategory.Other, "Weather"),
        ), AppAccessStore(file).current().classifications)
        assertEquals(listOf(bank), recommendedApps(apps, reopened.current()))
    }

    @Test fun refreshRetriesLegacyPlaceholderAndKeepsRecordedChoices() = runTest {
        val legacy = """{
            "version":1,"blocked":["com.example.blocked"],"shareAllowed":["com.example.blocked"],
            "classifications":{
                "${bank.first}":{"category":"Unknown","reason":"","manual":false},
                "${notes.first}":{"category":"Unknown","reason":"","manual":true},
                "com.example.unclear":{"category":"Unknown","reason":"Unclear purpose","manual":false},
                "com.example.blocked":{"category":"Finance","reason":"","manual":false}
            }
        }"""
        file.writeText(legacy)
        val store = AppAccessStore(file)
        val before = store.current()
        assertTrue(before.available)
        assertFalse(bank.first in before.classifications)
        assertEquals(legacy, file.readText())
        val apps = listOf(bank, notes, "com.example.unclear" to "Fixture Unknown", "com.example.blocked" to "Fixture Blocked")
        val model = FixtureModel { bankReply }
        refresh(store, apps, model)

        assertEquals(listOf(listOf(bank.first)), model.requests)
        val after = AppAccessStore(file).current()
        assertEquals(before.classifications + (bank.first to AppClassification(AppCategory.Finance, "Payments")), after.classifications)
        assertEquals(before.blocked, after.blocked)
        assertEquals(before.shareAllowed, after.shareAllowed)
        assertEquals(listOf(bank), recommendedApps(apps, after))
    }

    @Test fun completeClassificationAndRecommendationStillWork() = runTest {
        val apps = listOf(bank, notes)
        val store = AppAccessStore(file)
        val complete = FixtureModel { "${bankReply.dropLast(1)},${notesReply.drop(1)}" }
        refresh(store, apps, complete)
        assertEquals(listOf(listOf(bank.first, notes.first)), complete.requests)
        assertEquals(AppClassification(AppCategory.Finance, "Payments"), store.current().classifications[bank.first])
        assertEquals(AppClassification(AppCategory.Productivity, "Notes"), store.current().classifications[notes.first])
        assertEquals(listOf(bank), recommendedApps(apps, store.current()))
        store.setBlocked(bank.first, true)
        assertTrue(recommendedApps(apps, store.current()).isEmpty())

        val reopened = AppAccessStore(file)
        val second = FixtureModel { "[]" }
        refresh(reopened, apps, second)
        assertTrue(second.requests.isEmpty())
        assertEquals(store.current().classifications, reopened.current().classifications)
    }

    @Test fun explicitUnknownWithoutAReasonRemainsClassifiedAfterReopening() = runTest {
        val store = AppAccessStore(file)
        val model = FixtureModel { """[{"package":"${bank.first}","category":"Unknown","reason":""}]""" }
        refresh(store, listOf(bank), model)
        store.setBlocked(bank.first, true)

        val reopened = AppAccessStore(file)
        val second = FixtureModel { bankReply }
        refresh(reopened, listOf(bank), second)
        assertTrue(second.requests.isEmpty())
        assertEquals(AppClassification(AppCategory.Unknown), reopened.current().classifications[bank.first])
    }

    @Test fun lateModelReplyKeepsClassificationsRecordedInTheMeantime() = runTest {
        val store = AppAccessStore(file)
        val manual = AppClassification(AppCategory.Unknown, manual = true)
        val automatic = AppClassification(AppCategory.Other, "Previously classified")
        val model = FixtureModel {
            store.classify(mapOf(bank.first to manual, notes.first to automatic))
            "${bankReply.dropLast(1)},${notesReply.drop(1)}"
        }
        refresh(store, listOf(bank, notes), model)
        assertEquals(listOf(listOf(bank.first, notes.first)), model.requests)
        assertEquals(mapOf(bank.first to manual, notes.first to automatic), AppAccessStore(file).current().classifications)
    }

    private suspend fun refresh(store: AppAccessStore, apps: List<Pair<String, String>>, model: ChatModel) {
        val classifier = AppClassifier(model)
        for (batch in store.current().appsNeedingClassification(apps).chunked(30)) {
            store.classifyAutomatically(classifier.classify(batch))
        }
    }

    private class FixtureModel(private val reply: () -> String) : ChatModel {
        val requests = mutableListOf<List<String>>()
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)

        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            val input = Json.parseToJsonElement((messages.single().parts.single() as Part.Text).text).jsonObject
            requests += input.getValue("apps").jsonArray.map { it.jsonObject.getValue("package").jsonPrimitive.content }
            return ModelReply(listOf(Part.Text(reply())), StopReason.EndTurn, null)
        }
    }
}
