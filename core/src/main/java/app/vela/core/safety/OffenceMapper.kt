package app.vela.core.safety

import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/** The category an offence description falls in, and whether the description says a weapon was involved. */
class MappedOffence(val category: SafetyCategory, val weapon: Boolean)

/**
 * Maps the free-text offence labels of any police feed (English, French, Spanish and Portuguese) to [SafetyCategory].
 * One mapper serves every source: the source joins the label fields it has (category, description, sub-category) and
 * passes the text. Order matters and is pinned by tests: weapons possession, bike, robbery, person theft, vehicle,
 * then violence, so "Larceny from person" is never read as vehicle crime, "Robbery - purse snatch" stays a robbery
 * and "Assault with weapon" stays violence. Accents are stripped first ("vélo" is "velo").
 * Estonian police words map too ("pisivargus" is pickpocketing, "jalgratta ... vargus" bicycle theft, "mootorsoiduki vargus" vehicle theft,
 * "roovimine" robbery, "kehaline vaarkohtlemine" violence).
 * Spanish and Portuguese map the same way: "robo/roubo a transeunte" is robbery, "robo/roubo de vehiculo"
 * and "hurto/furto de automotor" are vehicle crime, "homicidio", "lesiones", "feminicidio" and "estupro" are
 * violence. A vehicle word with a robo/roubo word and no person word is vehicle crime first (so
 * "robo de vehiculo" reads as vehicle crime even though it says robo); "larceny from person in vehicle"
 * still reads as person theft because the person word exempts it.
 * Threats without contact ("Intimidation") are no violence, a stolen car found again is no new theft, and a motor scooter is a vehicle.
 * A feed with NIBRS offense codes is read by them ([CODES]); its words only say whether a weapon was used and which theft was of a bike.
 * Anything else (burglary of a home, fraud, damage, drugs) is not a traveller category and maps to null.
 */
object OffenceMapper {
    private val NON_VIOLENT = Regex("""non[\s-]?violent|\bno violence|without violence|sans violence""")
    private val SEPARATORS = Regex("""[-_/,;:()]+""")
    private val SPACES = Regex("""\s+""")
    private val VIOLENT_WORDS = Regex("""assault|battery|homicide|murder|manslaughter|rape|sexual|sex offen|sex (abuse|assault)|stabbing|shooting|wounding|violen|kidnap|abduct|strangl|offen[cs]es? against (a )?person|agress|voies de fait|homicidio|lesion|lesao|femicidio|feminicidio|estupro|secuestro|violaci|vaarkohtlemine|\brapist|deprivation of freedom|forcible confinement|ass?lt\d*\b""")
    private val WEAPON_POSSESSION = Regex("""possession of weapons?|weapons? (violation|offen[cs]e|possession|poss|law|carrying|unlawful|illegal)|dangerous weapons?|offensive weapons?|^weapons?\b|firearms? (offen[cs]e|violations?|possession)|port d.arme""")
    private val NO_WEAPON = Regex("""(no|without|sans|non) (a )?(weapons?|arme|armes|firearms?|guns?|knife|knives)|non armed""")
    private val ACCENTS = Regex("""\p{M}+""")
    private val WEAPON_INVOLVED = Regex("""handgun|firearm|knife|\bgun\b|weapon|shooting|stabbing|\barmed\b|\barme\b""")
    private val BIKE = Regex("""bicycle|\bbike\b|\bbikes\b|velo|bici|jalgratt""")
    private val THEFT_WORDS = Regex("""theft|larceny|larc\b|stolen|steal|burgl|break|snatch|hurto|furto|uumv|unauthori[sz]ed use of (a |an )?(motor )?vehicles?|vol\b|vol de|vol dans|vol sur|vargus""")
    private val PERSON = Regex("""from the person|from person|person theft|theft person|pick ?pocket|pocket ?picking|purse ?snatch|snatch|vol (a|à) la tire|vol sur (la )?personne|\bpersonas?\b|transeunte|celular|telefone|telefono""")
    private val PERSON_STRONG = Regex("""from the person|from a person|from person|person theft|theft person|pick ?pocket|pocket ?picking|purse ?snatch|snatch|vol (a|à) la tire|vol sur (la )?personne|pisivargus|taskuvargus|mobiiltelefon""")
    private val PERSON_WEAK = Regex("""\bpersonas?\b|transeunte|celular|telefone|telefono""")
    private val ROBBERY = Regex("""robber|hold ?up|mugging|carjack|hijack|vols? qualifi|\brobos?\b|roubos?|atraco|asalto|\brapina\b|latrocinio|roovimine""")
    private val ROBBERY_ES_PT = Regex("""\brobos?\b|roubos?""")
    private val VEHICLE_WORDS = Regex("""vehicle|vehicule|véhicule|veiculo|veiculos|vehiculo|vehiculos|automobile|\bauto\b|\bcar\b|motorcycle|motor|\bmvt\b|unauthorized use|\btruck\b|automotor|motocicleta|\bmoto\b|autopart|uumv|motr|vehc|\bmv\b|soiduk|soiduauto""")

    private val THREAT = Regex("""\bintimidation\b""")
    private val CONTACT = Regex("""(simple|aggravated|sexual) assault|batter|strangl|\brape|homicide|murder|kidnap|with (a )?(dangerous |deadly )?weapon""")
    private val RECOVERED = Regex("""recovered only|recover(ed)? stolen""")
    private val SCOOTER = Regex("""scooter|moped""")

    /** Offense codes of the FBI's incident reporting system (NIBRS) by category. Threats (13C) are left out. */
    private val CODES: Map<String, SafetyCategory> = mapOf(
        SafetyCategory.VIOLENCE to listOf("09A", "09B", "100", "11A", "11B", "11C", "11D", "13A", "13B", "36A", "36B"),
        SafetyCategory.ROBBERY to listOf("120"),
        SafetyCategory.THEFT_PERSON to listOf("23A", "23B"),
        SafetyCategory.VEHICLE to listOf("23F", "23G", "240"),
        SafetyCategory.WEAPONS to listOf("520"),
    ).flatMap { (category, codes) -> codes.map { it to category } }.toMap()

    /** The offence text, lower-cased with punctuation flattened, or null for blank. */
    private fun norm(text: String): String? {
        val t = SPACES.replace(SEPARATORS.replace(text.lowercase(), " "), " ").trim()
        return t.ifEmpty { null }
    }

    /** The answer for each label seen: a feed repeats a few hundred labels over tens of thousands of rows. */
    private val answers = ConcurrentHashMap<String, Optional<MappedOffence>>()
    private const val MAX_ANSWERS = 5_000

    fun map(text: String): MappedOffence? {
        if (answers.size >= MAX_ANSWERS) answers.clear()
        return answers.getOrPut(text) { Optional.ofNullable(classify(text)) }.orElse(null)
    }

    /** Reads a row by its NIBRS [code] when it has one, else by its words. */
    fun map(code: String?, text: String): MappedOffence? {
        val c = code?.trim()?.uppercase()?.takeIf { it.any(Char::isLetterOrDigit) } ?: return map(text)
        val words = map(text)
        val category = CODES[c] ?: return words?.takeIf { it.category == SafetyCategory.BIKE_THEFT }
        return MappedOffence(category, category == SafetyCategory.WEAPONS || words?.weapon == true)
    }

    private fun classify(text: String): MappedOffence? {
        val t0 = norm(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).let { ACCENTS.replace(it, "") }) ?: return null
        val t = NON_VIOLENT.replace(t0, "")
        val weaponInvolved = WEAPON_INVOLVED.containsMatchIn(NO_WEAPON.replace(t, ""))
        if (WEAPON_POSSESSION.containsMatchIn(t) && !VIOLENT_WORDS.containsMatchIn(t) && !ROBBERY.containsMatchIn(t)) {
            return MappedOffence(SafetyCategory.WEAPONS, true)
        }
        if (RECOVERED.containsMatchIn(t) || (THREAT.containsMatchIn(t) && !CONTACT.containsMatchIn(t))) return null
        if (BIKE.containsMatchIn(t) && THEFT_WORDS.containsMatchIn(t) && !SCOOTER.containsMatchIn(t)) return MappedOffence(SafetyCategory.BIKE_THEFT, false)
        // "robo/roubo de vehiculo" is vehicle crime, not robbery (English theft stays behind
        // robbery and person theft); a person word ("larceny from person in vehicle") keeps the person reading.
        if (VEHICLE_WORDS.containsMatchIn(t) && ROBBERY_ES_PT.containsMatchIn(t) && !PERSON.containsMatchIn(t) && !VIOLENT_WORDS.containsMatchIn(t)) {
            return MappedOffence(SafetyCategory.VEHICLE, false)
        }
        if (ROBBERY.containsMatchIn(t)) return MappedOffence(SafetyCategory.ROBBERY, weaponInvolved)
        if (PERSON_STRONG.containsMatchIn(t) || (PERSON_WEAK.containsMatchIn(t) && THEFT_WORDS.containsMatchIn(t))) {
            return MappedOffence(SafetyCategory.THEFT_PERSON, false)
        }
        if (VEHICLE_WORDS.containsMatchIn(t) && THEFT_WORDS.containsMatchIn(t) && !VIOLENT_WORDS.containsMatchIn(t)) {
            return MappedOffence(SafetyCategory.VEHICLE, false)
        }
        if (t == "vehicle crime") return MappedOffence(SafetyCategory.VEHICLE, false)
        if (VIOLENT_WORDS.containsMatchIn(t)) return MappedOffence(SafetyCategory.VIOLENCE, weaponInvolved)
        return null
    }
}
