// Small stand-ins for the Expo classes the browser engine extends, so it runs without React Native.
@file:Suppress("unused")
package expo.modules.kotlin

import android.app.Activity

class AppContext(val currentActivity: Activity?)

interface Promise {
    fun resolve(value: Any?)
    fun reject(code: String, message: String?, cause: Throwable?)
}
