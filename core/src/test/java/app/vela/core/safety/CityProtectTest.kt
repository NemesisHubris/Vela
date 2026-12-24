package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CityProtectTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val center = LatLng(38.5450, -121.7400)
    private val place = SafetyRequest(center, window)

    private class Http(val answer: (String) -> String?) : SafetyHttp {
        val bodies = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            synchronized(bodies) { bodies += body!! }
            return answer(body!!)?.let(::ok)
        }
    }

    private fun row(type: Int, text: String, ccn: String, date: String = "2026-10-02T17:20:00.000Z") =
        """{"ccn":"$ccn","customerId":"town.example","date":"$date","incidentType":"$text","parentIncidentTypeId":$type,"location":{"type":"Point","coordinates":[-121.7401,38.5451]}}"""

    private fun reply(vararg rows: String) = """{"result":{"list":{"incidents":[${rows.joinToString(",")}]}}}"""

    private fun value(r: SafetyResult<SafetyData>) = (r as SafetyResult.Data).value as PointData

    @Test fun `traffic stops and medical calls are neither asked for nor counted`() = runBlocking {
        val http = Http {
            reply(
                row(149, "ASSAULT SIMPLE", "1"), row(149, "DISTURBANCE", "2"), row(149, "MEDICAL ASSIST", "3"),
                row(14, "TRAFFIC STOP", "4"), row(16, "EMS", "5"), row(98, "ROBBERY ARMED", "6"), row(98, "Burglary", "8"), row(149, "SEX OFFENDER REGISTRY CHECK", "9"), row(101, "THEFT FROM MV", "7"),
            )
        }
        val data = value(CityProtectSource(SafetyFetcher(http)).loadResult(place))
        assertEquals(listOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE), data.records.map { it.category })
        assertNull("the times are in UTC", data.records[0].hour)
        assertTrue(data.records[1].weapon)
        val asked = parseObject(http.bodies.single())!!["propertyMap"] as kotlinx.serialization.json.JsonObject
        val types = asked.s("parentIncidentTypeIds")!!.split(',')
        assertTrue(listOf("12", "14", "15", "16", "161").none { it in types }) // quality of life, police activity, fire, emergency, community
        assertTrue("every value is text", asked.values.all { (it as kotlinx.serialization.json.JsonPrimitive).isString })
    }

    @Test fun `a call and its report are one crime`() = runBlocking {
        val http = Http { reply(row(98, "CFS ROBBERY", "26-1"), row(98, "RMS ROBBERY", "26-1"), row(149, "RMS ASSAULT", "26-1"), row(98, "RMS ROBBERY", "26-2")) }
        val data = value(CityProtectSource(SafetyFetcher(http)).loadResult(place))
        assertEquals(mapOf(SafetyCategory.ROBBERY to 2, SafetyCategory.VIOLENCE to 1), data.records.groupingBy { it.category }.eachCount())
    }

    /** The service gives [CityProtectSource.PAGE] rows more than the offset. */
    @Test fun `the next page starts after the rows read, up to the limit`() = runBlocking {
        fun offset(body: String) = Regex("\"offset\":(\\d+)").find(body)!!.groupValues[1].toInt()
        fun served(total: Int) = Http { b ->
            val from = offset(b)
            reply(*Array((from + CityProtectSource.PAGE).coerceAtMost((total - from).coerceAtLeast(0))) { row(149, "ASSAULT", "a${from + it}") })
        }
        val some = served(5_000)
        val data = value(CityProtectSource(SafetyFetcher(some)).loadResult(place))
        assertEquals(5_000, data.records.size)
        assertFalse(data.truncated)
        val endless = served(1_000_000)
        val cut = value(CityProtectSource(SafetyFetcher(endless)).loadResult(place))
        assertTrue(cut.truncated)
        assertEquals(14_000, cut.records.size)
        assertEquals(listOf(0, 2_000, 6_000), endless.bodies.map(::offset))
    }

    @Test fun `no report is empty and a refusal is a failure`() = runBlocking {
        assertEquals(SafetyResult.Empty, CityProtectSource(SafetyFetcher(Http { reply() })).loadResult(place))
        assertEquals(SafetyResult.Failed, CityProtectSource(SafetyFetcher(Http { null })).loadResult(place))
        assertEquals(SafetyResult.Failed, CityProtectSource(SafetyFetcher(Http { """{"name":"Bad Request"}""" })).loadResult(place))
    }

    @Test fun `a quiet corner of a town does not hold the town back`() = runBlocking {
        val quiet = CityProtectSource(SafetyFetcher(Http { reply() })).localBaseline(center, window, null)
        assertEquals(setOf(0.05), quiet!!.scale.values.toSet())
        assertNull(CityProtectSource(SafetyFetcher(Http { null })).localBaseline(center, window, null))
        val busy = CityProtectSource(SafetyFetcher(Http { reply(row(98, "ROBBERY", "1")) })).localBaseline(center, window, null)
        assertEquals(CityProtectSource.TRACKED, busy!!.scale.keys)
    }

    @Test fun `a category the town's agency leaves out is not tracked there`() = runBlocking {
        val source = CityProtectSource(SafetyFetcher(Http { reply(row(98, "ROBBERY", "1")) }))
        val laredo = LatLng(27.5064, -99.5075)
        assertEquals("cityprotect-laredo-tx", SafetyProfiles.at(laredo)?.id)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY), value(source.loadResult(SafetyRequest(laredo, window))).tracked)
        assertEquals(CityProtectSource.TRACKED, value(source.loadResult(place)).tracked)
    }

    @Test fun `the town table reads and its areas do not reach far past a town`() {
        val towns = UsTownAreas.read("cityprotect")
        assertTrue(towns.size > 50)
        assertEquals(towns.size, towns.map { it.id }.toSet().size)
        for (t in towns) {
            assertTrue(t.id, t.residents > 0 && t.boxes.isNotEmpty())
            assertTrue(t.id, t.boxes.all { it.north > it.south && it.east > it.west && it.south > 18 && it.north < 72 && it.east < -66 })
        }
    }
}
