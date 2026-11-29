package com.anotir.stemlab

import android.app.Application
import android.content.Context
import com.anotir.stemlab.data.AppDatabase
import com.anotir.stemlab.data.SongRepository
import com.anotir.stemlab.player.Exporter
import com.anotir.stemlab.separation.ModelManager

/** Composition root. Manual DI keeps the graph explicit and the build free of annotation processors. */
class AppContainer(context: Context) {
    val database: AppDatabase by lazy { AppDatabase.create(context) }
    val repository: SongRepository by lazy { SongRepository(context, database.songs()) }
    val models: ModelManager by lazy { ModelManager(context) }
    val exporter: Exporter by lazy { Exporter(context) }
}

class StemLabApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

val Context.appContainer: AppContainer get() = (applicationContext as StemLabApp).container
