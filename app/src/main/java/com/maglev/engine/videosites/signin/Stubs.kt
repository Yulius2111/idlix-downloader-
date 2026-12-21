package com.maglev.engine.videosites.signin

import android.content.Context

object PrivateMarker {
    fun mark(c: Context) {}
    fun unmark(c: Context): Boolean = false
    fun runCleanup(c: Context, remove: (done: () -> Unit) -> Unit) {}
}

object SignInStore {
    fun dropAllHere(c: Context) {}
}
