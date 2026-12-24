package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** JSON for the stored assessment and baseline. */
internal object SafetyCodec {
    fun encode(a: SafetyAssessment, monthsCovered: Int? = null): String = buildJsonObject {
        put("lat", a.center.lat); put("lng", a.center.lng); put("src", a.sourceId); put("attr", a.attribution)
        put("period", a.periodLabel); put("unit", a.unitPhrase); put("city", a.cityName)
        if (a.usualFor != a.cityName) put("usual", a.usualFor)
        put("exp", a.exposureAdjusted); put("trunc", a.truncated); put("at", a.computedAtMs)
        if (a.generalTheft) put("gt", true)
        a.areaSource?.let { d ->
            put("ad", buildJsonObject {
                put("n", d.areaName); put("u", d.unit.name); put("res", d.residents ?: 0); put("ref", d.referenceName); put("per", d.period); put("gt", d.generalTheft)
                put("c", buildJsonObject { d.counts.forEach { (c, n) -> put(c.key, n) } })
                put("r", buildJsonObject { d.referencePer1000.forEach { (c, v) -> put(c.key, v) } })
            })
        }
        put("tier", a.tier.name); put("tierLabel", a.tierLabel); put("area", a.areaName); a.dataYear?.let { put("year", it) }
        if (monthsCovered != null) put("mc", monthsCovered)
        put("rates", buildJsonObject { a.ratesPer100k.forEach { (c, v) -> put(c.key, v) } })
        a.busiest?.let { put("busyStart", it.startHour); put("busyShare", it.share) }
        put("counts", buildJsonObject { a.counts.forEach { (c, n) -> put(c.key, n) } })
        put(
            "notices",
            buildJsonArray {
                a.notices.forEach { n ->
                    add(
                        buildJsonObject {
                            put("cat", n.category.key); put("lvl", n.level.name); put("n", n.count); put("exp", n.expected)
                            put("ratio", n.ratio); put("w", n.weaponCount); n.trendPct?.let { put("trend", it) }
                            put("unit", n.unitPhrase); put("head", n.headline); put("text", n.text)
                        },
                    )
                }
            },
        )
    }.toString()

    fun decode(json: String): SafetyAssessment? = try {
        val o = parseObject(json)!!
        val notices = (o["notices"] as JsonArray).map { e ->
            val n = e as JsonObject
            SafetyNotice(
                category = cat(n.s("cat")!!), level = SafetyLevel.valueOf(n.s("lvl")!!), count = n["n"].dbl()!!.toInt(),
                expected = n["exp"].dbl()!!, ratio = n["ratio"].dbl()!!, weaponCount = n["w"].dbl()!!.toInt(),
                trendPct = n["trend"].dbl()?.toInt(), unitPhrase = n.s("unit")!!, headline = n.s("head")!!, text = n.s("text")!!,
            )
        }
        val counts = o["counts"] as JsonObject
        SafetyAssessment(
            center = LatLng(o["lat"].dbl()!!, o["lng"].dbl()!!), sourceId = o.s("src")!!, attribution = o.s("attr")!!,
            periodLabel = o.s("period")!!, unitPhrase = o.s("unit")!!, cityName = o.s("city")!!, notices = notices,
            counts = SafetyCategory.entries.mapNotNull { c -> counts[c.key].dbl()?.toInt()?.let { c to it } }.toMap(),
            busiest = o["busyStart"].dbl()?.let { BusiestHours(it.toInt(), o["busyShare"].dbl() ?: 0.0) },
            exposureAdjusted = (o["exp"] as JsonPrimitive).content == "true", truncated = (o["trunc"] as JsonPrimitive).content == "true",
            computedAtMs = o["at"].dbl()!!.toLong(),
            tier = o.s("tier")?.let { SafetyTier.valueOf(it) } ?: SafetyTier.POINT,
            tierLabel = o.s("tierLabel") ?: (o.s("tier")?.let { SafetyTier.valueOf(it) } ?: SafetyTier.POINT).label,
            areaName = o.s("area") ?: o.s("city")!!, dataYear = o["year"].dbl()?.toInt(),
            ratesPer100k = (o["rates"] as? JsonObject)?.let { r -> SafetyCategory.entries.mapNotNull { c -> r[c.key].dbl()?.let { c to it } }.toMap() } ?: emptyMap(),
            generalTheft = (o["gt"] as? JsonPrimitive)?.content == "true",
            areaSource = (o["ad"] as? JsonObject)?.let { ad ->
                val cs = ad["c"] as JsonObject; val rs = ad["r"] as JsonObject
                val counts = SafetyCategory.entries.mapNotNull { c -> cs[c.key].dbl()?.toInt()?.let { c to it } }.toMap()
                AreaData(
                    o.s("src")!!, ad.s("n")!!, AreaUnit.valueOf(ad.s("u")!!), counts, ad["res"].dbl()?.toInt(),
                    SafetyCategory.entries.mapNotNull { c -> rs[c.key].dbl()?.let { c to it } }.toMap(), ad.s("ref")!!, ad.s("per")!!,
                    counts.keys, (ad["gt"] as? JsonPrimitive)?.content == "true", compare = true,
                )
            },
            usualFor = o.s("usual") ?: o.s("city")!!,
        )
    } catch (e: Exception) {
        null
    }

    private fun cat(key: String): SafetyCategory = SafetyCategory.entries.first { it.key == key }

    /** The stored month count for the store-hit log (null when an older entry has none). */
    fun monthsOf(json: String): Int? = try {
        parseObject(json)?.get("mc").dbl()?.toInt()
    } catch (e: Exception) {
        null
    }

    fun encodeBaseline(b: CityBaseline): String = buildJsonObject { put("_name", b.cityName); put("_usual", b.usualFor); b.scale.forEach { (c, v) -> put(c.key, v) } }.toString()

    fun decodeBaseline(cityName: String, json: String): CityBaseline? = try {
        val o = parseObject(json)!!
        val name = o.s("_name") ?: cityName
        CityBaseline(name, SafetyCategory.entries.mapNotNull { c -> o[c.key].dbl()?.let { c to it } }.toMap(), o.s("_usual") ?: name)
    } catch (e: Exception) {
        null
    }
}
