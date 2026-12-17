package com.camflow

import android.app.Application
import com.camflow.core.data.db.CamFlowDatabase
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.storage.EventStorageManager

class CamFlowApp : Application() {

    val database: CamFlowDatabase by lazy {
        CamFlowDatabase.getInstance(this)
    }

    val settingsDataStore: SettingsDataStore by lazy {
        SettingsDataStore(this)
    }

    val storageManager: EventStorageManager by lazy {
        EventStorageManager.fromDatabase(database)
    }
}
