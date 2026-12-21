package com.maglev.engine

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

object EngineHost {
    const val GOV_PREFS = "maglev_governance"
    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
