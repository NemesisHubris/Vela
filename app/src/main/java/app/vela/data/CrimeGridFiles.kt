package app.vela.data

import android.content.Context
import app.vela.core.safety.CrimeGridStore
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The crime grid files of the app (SPEC 7.8): a copy bundled in `assets/crimegrid/`, and newer ones from the `crime-grid` release in
 * `filesDir/crimegrid/`. The newest bake is used.
 */
object CrimeGridFiles {
    private const val FOLDER = "crimegrid"

    fun store(context: Context) = CrimeGridStore(
        dir = { File(context.filesDir, FOLDER) },
        http = OkHttpClient.Builder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build(),
        bundle = object : CrimeGridStore.Bundle {
            override val version get() = open("version.txt").bufferedReader().use { it.readText() }.trim().toInt()
            override val names get() = context.assets.list(FOLDER).orEmpty().toList()
            override fun open(name: String) = context.assets.open("$FOLDER/$name")
        },
    )
}
