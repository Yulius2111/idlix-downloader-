package expo.modules.kotlin.viewevent

import expo.modules.kotlin.views.ExpoView
import kotlin.reflect.KProperty

class EventDispatcher<T> {
    operator fun getValue(view: Any?, property: KProperty<*>): (T) -> Unit =
        { (view as ExpoView).onEvent(property.name, it) }
}
