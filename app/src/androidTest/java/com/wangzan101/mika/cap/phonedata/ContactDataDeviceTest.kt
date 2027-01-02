package com.wangzan101.mika.cap.phonedata

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 只改联系人的一项,在系统通讯录里核对其它项还在。只动自己建的那条联系人,测完删掉。 */
@RunWith(AndroidJUnit4::class)
class ContactDataDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver get() = context.contentResolver
    private var raw = 0L

    @Before fun addContact() {
        for (p in listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, p)
        }
        raw = ContentUris.parseId(resolver.insert(RawContacts.CONTENT_URI, ContentValues())!!)
    }

    @After fun removeContact() {
        resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI, raw).buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build(), null, null)
    }

    @Test fun changingTheCompanyKeepsTitleAndDepartment() {
        add(Organization.CONTENT_ITEM_TYPE, Organization.COMPANY to "Acme", Organization.TITLE to "CTO", Organization.DEPARTMENT to "R&D")
        save("org" to "Globex")
        assertEquals(listOf("Globex|CTO|R&D"), organizations())
        save("title" to "CEO")
        assertEquals(listOf("Globex|CEO|R&D"), organizations())
    }

    @Test fun aContactWithoutACompanyGetsOne() {
        add(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME to "Mika device test")
        save("org" to "Globex", "title" to "CEO")
        assertEquals(listOf("Globex|CEO|-"), organizations())
    }

    @Test fun changingTheBirthdayKeepsOtherDates() {
        add(Event.CONTENT_ITEM_TYPE, Event.START_DATE to "1990-01-01", Event.TYPE to Event.TYPE_BIRTHDAY)
        add(Event.CONTENT_ITEM_TYPE, Event.START_DATE to "2015-06-01", Event.TYPE to Event.TYPE_ANNIVERSARY)
        save("birthday" to "1990-05-01")
        assertEquals(setOf("1990-05-01|${Event.TYPE_BIRTHDAY}", "2015-06-01|${Event.TYPE_ANNIVERSARY}"),
            rows(Event.CONTENT_ITEM_TYPE, Event.START_DATE, Event.TYPE).toSet())
    }

    private fun save(vararg fields: Pair<String, String>) {
        val contact = resolver.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI, raw), arrayOf(RawContacts.CONTACT_ID), null, null, null)!!
            .use { it.moveToFirst(); it.getLong(0) }
        val r = CommsData(context, ShellBroker(context, { null }, { null }))
            .contactSave(JsonObject(mapOf("id" to JsonPrimitive(contact.toString()), "fields" to JsonObject(fields.associate { (k, v) -> k to JsonPrimitive(v) }))))
        assertEquals(r.toString(), "true", r["ok"]?.jsonPrimitive?.content)
    }

    private fun add(mime: String, vararg values: Pair<String, Any>) {
        resolver.insert(Data.CONTENT_URI, ContentValues().apply {
            put(Data.RAW_CONTACT_ID, raw); put(Data.MIMETYPE, mime)
            values.forEach { (k, v) -> put(k, v.toString()) }
        })!!
    }

    private fun organizations() = rows(Organization.CONTENT_ITEM_TYPE, Organization.COMPANY, Organization.TITLE, Organization.DEPARTMENT)

    private fun rows(mime: String, vararg cols: String): List<String> =
        resolver.query(Data.CONTENT_URI, cols, "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?", arrayOf(raw.toString(), mime), null)!!.use { c ->
            buildList { while (c.moveToNext()) add(cols.indices.joinToString("|") { c.getString(it) ?: "-" }) }
        }
}
