package com.luma.photos

import android.app.Application
import com.luma.photos.data.AndroidCatalogAccess
import com.luma.photos.data.AndroidMediaCatalog
import com.luma.photos.data.CatalogDatabase
import com.luma.photos.data.CatalogSynchronizer
import com.luma.photos.data.TimelineRepository

class LumaApplication : Application() {
    internal val library by lazy { LibraryDependencies(this) }
}

/** One process-owned database and writer. Foreground observation and decode belong to the UI session. */
internal class LibraryDependencies(app: Application) {
    private val database = CatalogDatabase.open(app)
    val provider = AndroidMediaCatalog(app)
    val access = AndroidCatalogAccess(app)
    val sync = CatalogSynchronizer(database, provider, access)
    val timeline = TimelineRepository(database)
}
