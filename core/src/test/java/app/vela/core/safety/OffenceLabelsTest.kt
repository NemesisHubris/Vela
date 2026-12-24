package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Test

/** The bake counts reports with `scripts/offence_mapper.py`; `scripts/test_offence_mapper.py` holds it to the same file. */
class OffenceLabelsTest {
    @Test fun `labels are read as the bake reads them`() {
        val lines = javaClass.getResource("/safety/offence_labels.tsv")!!.readText().lines().filter { it.isNotEmpty() && !it.startsWith("#") }
        for (line in lines) {
            val (label, kind) = line.split("\t")
            assertEquals(label, kind, OffenceMapper.map(label)?.category?.key ?: "-")
        }
    }
}
