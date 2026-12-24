package app.vela.core.safety

/** The bundled tables parsed so far, a few MB each. */
object SafetyTables {
    /** Lets them all go when the phone runs low on memory. Each is parsed again when a place needs it. */
    fun release() {
        SafetyHoods.release()
        AreaTables.release()
        FineTables.release()
    }
}
