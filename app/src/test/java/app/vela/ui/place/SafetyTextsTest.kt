package app.vela.ui.place

import app.vela.R
import app.vela.core.safety.Comparison
import app.vela.core.safety.SafetyClassifier
import app.vela.core.safety.SafetyWords
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** The string resources say the same as the English of the core model, so its tests hold for the app too. */
class SafetyTextsTest {
    private val xml = listOf(File("src/main/res/values/strings.xml"), File("app/src/main/res/values/strings.xml")).first { it.exists() }
        .let { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement }

    private fun elements(tag: String) = xml.getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }
    private val strings = elements("string").associate { it.getAttribute("name") to it.textContent.replace("\\'", "'").replace("\\\"", "\"") }
    private val plurals = elements("plurals").associate { p ->
        val items = p.getElementsByTagName("item")
        p.getAttribute("name") to (0 until items.length).map { items.item(it) as Element }.associate { it.getAttribute("quantity") to it.textContent }
    }

    private fun name(type: Class<*>, id: Int) = type.fields.first { it.getInt(null) == id }.name
    private val texts = SafetyTexts(
        Locale.US,
        { id, a -> String.format(Locale.US, strings.getValue(name(R.string::class.java, id)), *a) },
        { id, n, a -> String.format(Locale.US, plurals.getValue(name(R.plurals::class.java, id)).getValue(if (n == 1) "one" else "other"), *a) },
    )

    @Test fun `every text matches the core's English`() {
        val refs = listOf("the national average", "the city average", "the world median", "the US average", "the Rio de Janeiro state rate")
        val calls = buildList<SafetyWordsCall> {
            for ((k, title) in SafetyClassifier.KINDS.map { it.key to it.name } + listOf("homicide" to "Homicide", "something_new" to "Arson")) {
                add { it.kindTitle(k, title) }
                add { it.kindNoun(k, "homicides") }
            }
            for (w in listOf("neighborhood", "city", "borough", "commune", "municipality", "region", "country", "province", "police district", "ward")) {
                add { it.areaWord(w) }
                add { it.heading(it.areaWord(w), "Lyon") }
            }
            for (l in listOf("2025", "Nov 2025 to Oct 2026", "fourth quarter 2025", "Nov 2026")) {
                add { it.period(l) }
                add { it.periodIn(l) }
                add { it.periodFrom(l) }
            }
            for (n in listOf(0, 1, 2, 12345)) add { it.reports(n) }
            for (r in refs) {
                add { it.reference(r) }
                add { it.referenceRate(r, "360") }
            }
            for (s in Comparison.entries) add { it.comparison(s, it.reference("the US average"), 4) }
            for (well in listOf(true, false)) for (city in listOf("Toronto", null)) add { it.aboveUsual("12 reports", city, well) }
            add { it.aroundSpot() }
            add { it.periodYear() }
            add { it.rate("12") }
            add { it.mostly("robberies", null) }
            add { it.mostly("robberies", "car crime") }
            add { it.some("car crime") }
            add { it.fewReports() }
            add { it.lowFigures() }
            add { it.allReported() }
            add { it.wholeArea("country", "2023") }
            add { it.wholeArea("city", "") }
            add { it.policeData("Halifax") }
            add { it.areaData("Ontario") }
            add { it.captionKinds("Lyon") }
            add { it.captionTotal("Lyon") }
            add { it.fewResidents() }
            add { it.scaleSpot("Toronto") }
            add { it.scaleSpot(null) }
            add { it.scaleArea("Lyon", "the national average") }
            add { it.basisCountry("Japan", "0.2", "5.9") }
            add { it.basisArea("Lyon", "the national average") }
        }
        calls.forEachIndexed { i, call -> assertEquals("call $i", call(SafetyWords.ENGLISH), call(texts)) }
    }

    @Test fun `the busiest hours name the share`() {
        assertEquals(true, texts.busiest(18, 21, 34).endsWith("(34% of reports that give a time)"))
    }
}

private typealias SafetyWordsCall = (SafetyWords) -> String
