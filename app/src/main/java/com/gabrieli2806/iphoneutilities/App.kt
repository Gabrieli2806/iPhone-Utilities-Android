package com.gabrieli2806.iphoneutilities

import android.app.Application
import com.gabrieli2806.iphoneutilities.engine.Engine

class App : Application() {
    /** One for the app: the iPhone takes one connection of this phone at a time. */
    val engine by lazy { Engine(this) }
}
