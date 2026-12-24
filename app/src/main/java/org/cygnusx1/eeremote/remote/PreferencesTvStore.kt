package org.cygnusx1.eeremote.remote

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.cygnusx1.eeremote.protocol.FoundTv

class PreferencesTvStore(context: Context) : TvStore {
    private val preferences = context.getSharedPreferences("remote", Context.MODE_PRIVATE)

    override var lastTv: FoundTv?
        get() {
            val name = preferences.getString(LAST_NAME, null) ?: return null
            val host = preferences.getString(LAST_HOST, null) ?: return null
            return FoundTv(name, host, preferences.getInt(LAST_PORT, 0))
        }
        set(tv) = preferences.edit {
            putString(LAST_NAME, tv?.name)
            putString(LAST_HOST, tv?.host)
            putInt(LAST_PORT, tv?.port ?: 0)
        }

    override var swipePad: Boolean
        get() = preferences.getBoolean(SWIPE_PAD, false)
        set(value) = preferences.edit { putBoolean(SWIPE_PAD, value) }

    override fun certificateOf(tvName: String): X509Certificate? {
        val encoded = preferences.getString(CERTIFICATE + tvName, null) ?: return null
        return try {
            CertificateFactory.getInstance("X.509").generateCertificate(Base64.decode(encoded, Base64.DEFAULT).inputStream()) as X509Certificate
        } catch (e: CertificateException) {
            null
        } catch (e: IllegalArgumentException) {
            null // Not Base64
        }
    }

    override fun setCertificate(tvName: String, certificate: X509Certificate) = preferences.edit {
        putString(CERTIFICATE + tvName, Base64.encodeToString(certificate.encoded, Base64.NO_WRAP))
    }

    private companion object {
        const val LAST_NAME = "last_name"
        const val LAST_HOST = "last_host"
        const val LAST_PORT = "last_port"
        const val SWIPE_PAD = "swipe_pad"
        const val CERTIFICATE = "certificate_"
    }
}
