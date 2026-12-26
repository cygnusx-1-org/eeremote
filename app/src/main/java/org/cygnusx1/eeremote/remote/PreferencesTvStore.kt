package org.cygnusx1.eeremote.remote

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.Paired
import org.cygnusx1.eeremote.protocol.TvKind

class PreferencesTvStore(context: Context) : TvStore {
    private val preferences = context.getSharedPreferences("remote", Context.MODE_PRIVATE)

    override var lastTv: FoundTv?
        get() {
            val name = preferences.getString(LAST_NAME, null) ?: return null
            val host = preferences.getString(LAST_HOST, null) ?: return null
            // Not there from versions that knew only one kind
            val kind = preferences.getString(LAST_KIND, null)
            return FoundTv(name, host, preferences.getInt(LAST_PORT, 0), TvKind.entries.find { it.name == kind } ?: TvKind.AndroidTv)
        }
        set(tv) = preferences.edit {
            putString(LAST_NAME, tv?.name)
            putString(LAST_HOST, tv?.host)
            putInt(LAST_PORT, tv?.port ?: 0)
            putString(LAST_KIND, tv?.kind?.name)
        }

    override var swipePad: Boolean
        get() = preferences.getBoolean(SWIPE_PAD, false)
        set(value) = preferences.edit { putBoolean(SWIPE_PAD, value) }

    override var controls: Boolean
        get() = preferences.getBoolean(CONTROLS, true)
        set(value) = preferences.edit { putBoolean(CONTROLS, value) }

    override val pairedTvs: Set<KnownTv>
        get() = preferences.all.keys.mapNotNullTo(HashSet()) { key ->
            when {
                key.startsWith(CERTIFICATE) -> KnownTv(key.removePrefix(CERTIFICATE), TvKind.AndroidTv)
                key.startsWith(FIRE_TV_TOKEN) -> KnownTv(key.removePrefix(FIRE_TV_TOKEN), TvKind.FireTv)
                else -> null
            }
        }

    override fun pairingOf(tv: FoundTv): Paired? = when (tv.kind) {
        TvKind.AndroidTv -> certificate(CERTIFICATE + tv.name)?.let { Paired(it) }
        TvKind.FireTv -> preferences.getString(FIRE_TV_TOKEN + tv.name, null)?.let { token ->
            certificate(FIRE_TV_CERTIFICATE + tv.name)?.let { Paired(it, token) }
        }
    }

    private fun certificate(key: String): X509Certificate? {
        val encoded = preferences.getString(key, null) ?: return null
        return try {
            CertificateFactory.getInstance("X.509").generateCertificate(Base64.decode(encoded, Base64.DEFAULT).inputStream()) as X509Certificate
        } catch (e: CertificateException) {
            null
        } catch (e: IllegalArgumentException) {
            null // Not Base64
        }
    }

    override fun setPairing(tv: FoundTv, paired: Paired) = preferences.edit {
        val certificate = Base64.encodeToString(paired.certificate.encoded, Base64.NO_WRAP)
        when (tv.kind) {
            TvKind.AndroidTv -> putString(CERTIFICATE + tv.name, certificate)
            TvKind.FireTv -> {
                putString(FIRE_TV_CERTIFICATE + tv.name, certificate)
                putString(FIRE_TV_TOKEN + tv.name, paired.token)
            }
        }
    }

    private companion object {
        const val LAST_NAME = "last_name"
        const val LAST_HOST = "last_host"
        const val LAST_PORT = "last_port"
        const val LAST_KIND = "last_kind"
        const val SWIPE_PAD = "swipe_pad"
        const val CONTROLS = "controls"
        const val CERTIFICATE = "certificate_"
        const val FIRE_TV_CERTIFICATE = "firetv_certificate_"
        const val FIRE_TV_TOKEN = "firetv_token_"
    }
}
