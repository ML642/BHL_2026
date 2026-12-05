package app.rubblemesh.spike

import android.app.Application
import app.rubblemesh.spike.mesh.MeshNode

class SpikeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        MeshNode.init(this)
    }
}
