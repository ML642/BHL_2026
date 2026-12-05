package app.rubblemesh

import android.app.Application

class RubbleMeshApp : Application() {
    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }

    companion object {
        lateinit var graph: AppGraph
            private set
    }
}
