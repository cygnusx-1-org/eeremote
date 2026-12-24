package org.cygnusx1.eeremote

import android.app.Application
import android.os.Build
import java.io.File
import kotlinx.coroutines.MainScope
import org.cygnusx1.eeremote.protocol.ClientIdentity
import org.cygnusx1.eeremote.protocol.DeviceInfo
import org.cygnusx1.eeremote.remote.DeviceMicrophone
import org.cygnusx1.eeremote.remote.LanNetworks
import org.cygnusx1.eeremote.remote.PreferencesTvStore
import org.cygnusx1.eeremote.remote.RemoteController

/** Holds the connection, which outlives the activity when the phone is turned. */
class RemoteApplication : Application() {
    val store by lazy { PreferencesTvStore(this) }
    val networks by lazy { LanNetworks(this) }

    val controller by lazy {
        RemoteController(
            scope = MainScope(),
            store = store,
            sockets = networks,
            device = DeviceInfo(
                model = Build.MODEL, maker = Build.MANUFACTURER, androidVersion = Build.VERSION.RELEASE, packageName = packageName,
                appVersion = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(),
            ),
            microphone = DeviceMicrophone(),
            loadIdentity = { ClientIdentity.load(File(noBackupFilesDir, "identity.p12"), "${Build.PRODUCT}/${Build.DEVICE}/${Build.MODEL}") },
            tvs = networks::tvs, isInLocalNetwork = networks::isInOne,
        )
    }
}
