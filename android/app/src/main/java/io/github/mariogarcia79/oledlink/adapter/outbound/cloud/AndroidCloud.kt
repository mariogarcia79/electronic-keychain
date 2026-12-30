package io.github.mariogarcia79.oledlink.adapter.outbound.cloud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import io.github.mariogarcia79.oledlink.R
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.MainActivity
import io.github.mariogarcia79.oledlink.domain.cloud.Aead
import io.github.mariogarcia79.oledlink.domain.cloud.B64u
import io.github.mariogarcia79.oledlink.domain.cloud.CachedGift
import io.github.mariogarcia79.oledlink.domain.cloud.Ids
import io.github.mariogarcia79.oledlink.domain.cloud.Json
import io.github.mariogarcia79.oledlink.domain.cloud.PublicKeys
import io.github.mariogarcia79.oledlink.domain.cloud.ReleaseKind
import io.github.mariogarcia79.oledlink.domain.cloud.SignedRelease
import io.github.mariogarcia79.oledlink.domain.cloud.long
import io.github.mariogarcia79.oledlink.domain.cloud.str
import io.github.mariogarcia79.oledlink.domain.port.outbound.CloudPrefs
import io.github.mariogarcia79.oledlink.domain.port.outbound.CoupleKeyStore
import io.github.mariogarcia79.oledlink.domain.port.outbound.IdentityKeys
import io.github.mariogarcia79.oledlink.domain.port.outbound.LocalCache
import io.github.mariogarcia79.oledlink.domain.port.outbound.Notifier
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

/**
 * Identity keys in the Android keystore: they never leave the phone.
 * The signing key is always there; the ECDH key too since Android 12. On Android 9-11 the keystore cannot do ECDH:
 * that key is generated in software and stored encrypted with a keystore AES key.
 */
class KeystoreIdentity(context: Context) : IdentityKeys {
    private val dhFile = File(context.noBackupFilesDir, "ojos-dh.bin")
    private val dhPubFile = File(context.noBackupFilesDir, "ojos-dh.pub")
    private val hardwareEcdh = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    override fun exists(): Boolean {
        val ks = keyStore()
        return ks.containsAlias(SIGN) && (if (hardwareEcdh) ks.containsAlias(DH) else dhFile.isFile && dhPubFile.isFile)
    }

    override fun create() {
        delete()
        val sign = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        sign.initialize(
            KeyGenParameterSpec.Builder(SIGN, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build(),
        )
        sign.generateKeyPair()
        if (hardwareEcdh) {
            val dh = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            dh.initialize(
                KeyGenParameterSpec.Builder(DH, KeyProperties.PURPOSE_AGREE_KEY)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .build(),
            )
            dh.generateKeyPair()
        } else {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            kg.init(
                KeyGenParameterSpec.Builder(WRAP, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            val wrap = kg.generateKey()
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, wrap)
            val pkcs8 = pair.private.encoded
            dhFile.writeBytes(c.iv + c.doFinal(pkcs8))
            pkcs8.fill(0)
            dhPubFile.writeBytes(pair.public.encoded)
        }
    }

    override fun delete() {
        val ks = keyStore()
        for (a in listOf(SIGN, DH, WRAP)) if (ks.containsAlias(a)) ks.deleteEntry(a)
        dhFile.delete()
        dhPubFile.delete()
    }

    override val signPub: String get() = B64u.encode(keyStore().getCertificate(SIGN).publicKey.encoded)

    override val dhPub: String get() = B64u.encode(if (hardwareEcdh) keyStore().getCertificate(DH).publicKey.encoded else dhPubFile.readBytes())

    override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(keyStore().getKey(SIGN, null) as PrivateKey)
        update(data)
        sign()
    }

    override fun agree(peerDhPub: String): ByteArray {
        val peer = PublicKeys.parse(peerDhPub)
        if (hardwareEcdh) {
            return KeyAgreement.getInstance("ECDH", "AndroidKeyStore").run {
                init(keyStore().getKey(DH, null) as PrivateKey)
                doPhase(peer, true)
                generateSecret()
            }
        }
        val blob = dhFile.readBytes()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, keyStore().getKey(WRAP, null) as SecretKey, GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        val pkcs8 = c.doFinal(blob.copyOfRange(12, blob.size))
        val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        pkcs8.fill(0)
        return KeyAgreement.getInstance("ECDH").run { init(priv); doPhase(peer, true); generateSecret() }
    }

    private companion object {
        const val SIGN = "ojos.sign"
        const val DH = "ojos.dh"
        const val WRAP = "ojos.dh-wrap"
    }
}

/** Gift key imported into the keystore: it can be used, but never read back. */
class KeystoreCoupleKeys(context: Context) : CoupleKeyStore {
    private val prefs = context.getSharedPreferences("ojos.couple", Context.MODE_PRIVATE)

    override fun save(coupleId: String, key: ByteArray) {
        keyStore().setEntry(
            ALIAS, KeyStore.SecretKeyEntry(SecretKeySpec(key, "AES")),
            KeyProtection.Builder(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        prefs.edit().putString("coupleId", coupleId).apply()
    }

    override fun aead(coupleId: String): Aead? {
        if (prefs.getString("coupleId", null) != coupleId) return null
        val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: return null
        return object : Aead {
            override fun encrypt(aad: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray> {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.ENCRYPT_MODE, key)          // the keystore picks the nonce
                c.updateAAD(aad)
                val ct = c.doFinal(plaintext)
                return c.iv to ct
            }

            override fun decrypt(nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
                c.updateAAD(aad)
                return c.doFinal(ciphertext)
            }
        }
    }

    override fun clear() {
        val ks = keyStore()
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        prefs.edit().clear().apply()
    }

    private companion object {
        const val ALIAS = "ojos.couple"
    }
}

class AndroidCloudPrefs(context: Context) : CloudPrefs {
    private val sp = context.getSharedPreferences("ojos.cloud", Context.MODE_PRIVATE)
    private fun s(k: String) = sp.getString(k, null)
    private fun s(k: String, v: String?) = sp.edit().putString(k, v).apply()

    override var userId: String? get() = s("userId"); set(v) = s("userId", v)
    override var name: String? get() = s("name"); set(v) = s("name", v)
    override var token: String? get() = s("token"); set(v) = s("token", v)
    override var tokenExpiresAt: Long get() = sp.getLong("tokenExpiresAt", 0); set(v) = sp.edit().putLong("tokenExpiresAt", v).apply()
    override var eventCursor: Long get() = sp.getLong("eventCursor", 0); set(v) = sp.edit().putLong("eventCursor", v).apply()
    override var pendingInviteId: String? get() = s("pendingInviteId"); set(v) = s("pendingInviteId", v)
    override var pendingSecret: String? get() = s("pendingSecret"); set(v) = s("pendingSecret", v)
    override var coupleId: String? get() = s("coupleId"); set(v) = s("coupleId", v)
    override var partnerId: String? get() = s("partnerId"); set(v) = s("partnerId", v)
    override var partnerName: String? get() = s("partnerName"); set(v) = s("partnerName", v)
    override var expectedPartnerTag: String? get() = s("expectedPartnerTag"); set(v) = s("expectedPartnerTag", v)
    override var safetyCode: String? get() = s("safetyCode"); set(v) = s("safetyCode", v)
    override var coupleConfirmed: Boolean get() = sp.getBoolean("coupleConfirmed", false); set(v) = sp.edit().putBoolean("coupleConfirmed", v).apply()
    override var lastFirmwareVersion: String? get() = s("lastFirmwareVersion"); set(v) = s("lastFirmwareVersion", v)
    override var pendingResults: String get() = s("pendingResults") ?: ""; set(v) = s("pendingResults", v)
}

/** Local copies in the app's private folder (no backup). Gifts stay encrypted. */
class FileCache(context: Context) : LocalCache {
    private val gifts = File(context.noBackupFilesDir, "cloud/gifts").apply { mkdirs() }
    private val releases = File(context.noBackupFilesDir, "cloud/releases").apply { mkdirs() }

    private fun giftFile(id: String, ext: String): File {
        require(Ids.ID.matches(id)) { "invalid identifier" }
        return File(gifts, "$id.$ext")
    }

    override fun putGift(gift: CachedGift, envelope: ByteArray) {
        giftFile(gift.giftId, "bin").writeBytes(envelope)
        giftFile(gift.giftId, "json").writeText(Json.stringify(mapOf(
            "giftId" to gift.giftId, "coupleId" to gift.coupleId, "senderId" to gift.senderId,
            "fromName" to gift.fromName, "receivedAt" to gift.receivedAt,
        )))
    }

    override fun gifts(): List<CachedGift> = (gifts.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f ->
        runCatching {
            val m = Json.obj(f.readText())
            CachedGift(m.str("giftId"), m.str("coupleId"), m.str("senderId"), m.str("fromName"), m.long("receivedAt"))
        }.getOrNull()
    }.sortedBy { it.receivedAt }

    override fun giftData(giftId: String): ByteArray? = giftFile(giftId, "bin").takeIf { it.isFile }?.readBytes()

    override fun deleteGift(giftId: String) {
        giftFile(giftId, "bin").delete()
        giftFile(giftId, "json").delete()
    }

    override fun putRelease(kind: ReleaseKind, release: SignedRelease, data: ByteArray) {
        val tmp = File(releases, "${kind.wire}.tmp")
        tmp.writeBytes(data)
        tmp.renameTo(File(releases, "${kind.wire}.bin"))
        File(releases, "${kind.wire}.json").writeText(Json.stringify(mapOf("manifest" to release.manifest, "signature" to release.signature)))
    }

    override fun release(kind: ReleaseKind): SignedRelease? = runCatching {
        val m = Json.obj(File(releases, "${kind.wire}.json").readText())
        SignedRelease(m.str("manifest"), m.str("signature"))
    }.getOrNull()

    override fun releaseFile(kind: ReleaseKind): File? = File(releases, "${kind.wire}.bin").takeIf { it.isFile }

    override fun deleteRelease(kind: ReleaseKind) {
        File(releases, "${kind.wire}.bin").delete()
        File(releases, "${kind.wire}.json").delete()
    }
}

class AndroidNotifier(private val context: Context) : Notifier {
    private val nm: NotificationManager = context.getSystemService(NotificationManager::class.java)!!

    init {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Regalos y avisos", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Regalos de tu pareja y actualizaciones de Ojos"
        })
    }

    private fun post(id: Int, title: String, text: String) {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ojos)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(id, n)
        } catch (_: SecurityException) {
            // no notification permission: the app shows it when opened
        }
    }

    override fun giftReceived(from: String) =
        post(1, "${from.ifBlank { "Tu pareja" }} te ha enviado un regalo", "Conecta el llavero para verlo en su pantalla.")

    override fun giftResult(result: String, partner: String) {
        val who = partner.ifBlank { "tu pareja" }
        when (result) {
            "no_space" -> post(2, "Tu regalo no ha cabido", "El llavero de $who no tenía espacio y no se ha podido recibir.")
            "delivered" -> post(2, "Regalo entregado", "Tu regalo ya está en el llavero de $who.")
            "expired" -> post(2, "Tu regalo ha caducado", "$who no conectó el llavero en 30 días.")
        }
    }

    override fun updateReady(kind: ReleaseKind, version: String) = post(
        3, "Actualización de Ojos",
        if (kind == ReleaseKind.APP) "Hay una versión nueva de la app ($version). Entra en Ojos para instalarla."
        else "Hay firmware nuevo para el llavero ($version). Entra en Ojos con el llavero cerca y se instalará solo.",
    )

    override fun coupleUnlinked(reason: String) = post(
        4, "Ya no estáis enlazados",
        if (reason == "recovery") "Tu pareja ha cambiado de móvil. Enviaos un enlace nuevo desde Ajustes." else "Podéis volver a enlazaros desde Ajustes.",
    )

    override fun accountApproved() = post(5, "Tu cuenta de Ojos está lista", "Ya puedes enlazarte con tu pareja y enviar regalos.")

    private companion object {
        const val CHANNEL = "ojos"
    }
}

/**
 * Installs the downloaded (already verified) APK. Since Android 12, if the app installed itself last time,
 * the update needs no confirmation; otherwise Android shows its install screen.
 */
class ApkInstaller(private val context: Context) {
    val versionCode: Long
        get() = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("ojos.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val pending = PendingIntent.getBroadcast(
                context, id, Intent(context, InstallReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            s.commit(pending.intentSender)
        }
    }
}

/** Installer result: if Android wants confirmation, open its screen. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) != PackageInstaller.STATUS_PENDING_USER_ACTION) return
        @Suppress("DEPRECATION")
        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(confirm)
        } catch (_: Exception) {
        }
    }
}
