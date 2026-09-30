package com.waotp.forwarder

import android.app.Notification
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Membaca notifikasi WhatsApp di PRIMARY device (emulator) dan
 * mem-forward isinya ke Ingest Server.
 *
 * WhatsApp memblokir OTP dari companion device, tapi notifikasi
 * di primary device tetap memuat teks OTP secara penuh.
 */
class OtpNotificationListener : NotificationListenerService() {

    private val executor =
        Executors.newSingleThreadExecutor()

    override fun onNotificationPosted(
        sbn: StatusBarNotification
    ) {

        val pkg = sbn.packageName

        if (pkg !in ALLOWED_PACKAGES) return

        val extras =
            sbn.notification.extras

        val channelId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                sbn.notification.channelId.orEmpty()
            } else {
                ""
            }

        // simSlot = 0 -> Sim Card Pertama
        // simSlot = 1 -> Sim Card Kedua
        val simSlot =
            Regex(
                "slot(\\d+)",
                RegexOption.IGNORE_CASE
            )
                .find(channelId)
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()

        Log.d(
            TAG,
            "Channel = $channelId"
        )

        Log.d(
            TAG,
            "SIM Slot = $simSlot"
        )

        val title =
            extras.getCharSequence(
                Notification.EXTRA_TITLE
            )?.toString() ?: ""

        val text =
            extras.getCharSequence(
                Notification.EXTRA_TEXT
            )?.toString()
                ?: extras.getCharSequence(
                    Notification.EXTRA_BIG_TEXT
                )?.toString()
                ?: ""

        if (text.isBlank()) return

        if (
            title.isBlank() &&
            text.startsWith("Checking")
        ) {
            return
        }

        forward(
            title = title,
            text = text,
            pkg = pkg,
            postedAt = sbn.postTime,
            simSlot = simSlot
        )
    }

    private fun forward(
        title: String,
        text: String,
        pkg: String,
        postedAt: Long,
        simSlot: Int?
    ) {

        val prefs = getSharedPreferences(
                        PREFS,
                        MODE_PRIVATE
                    )

        val storedUrl = prefs.getString(
                            "server_url",
                            null
                        ) ?: return

        val serverUrl = resolveIngestUrl(storedUrl)

        if (serverUrl.isEmpty()) return

        // Diperiksa lagi di sini, bukan hanya di layar konfigurasi: nilai lama
        // yang tersimpan sebelum aturan https, atau prefs yang diubah lewat ADB,
        // tidak pernah melewati validasi di MainActivity.
        if (!isAllowedIngestUrl(serverUrl, isDebuggable(this))) {
            Log.w(
                TAG,
                "Forward dibatalkan: Server URL bukan https"
            )
            return
        }

        // DEVICE CREDENTIAL
        val deviceId =
            prefs.getString(
                "device_id",
                ""
            ) ?: ""

        val privateKey =
            prefs.getString(
                "private_key",
                ""
            ) ?: ""

        if (deviceId.isBlank()) {
            Log.w(
                TAG,
                "Device ID belum diisi — notifikasi tidak diteruskan"
            )
            return
        }

        if (privateKey.isBlank()) {
            Log.w(
                TAG,
                "Private Key belum diisi — notifikasi tidak diteruskan"
            )

            return
        }

        // Ambil data

        val phone1 =
            prefs.getString(
                "phone1",
                ""
            ) ?: ""

        val phone2 =
            prefs.getString(
                "phone2",
                ""
            ) ?: ""

        val waType1 =
            prefs.getString(
                "wa_type1",
                "none"
            ) ?: "none"

        val waType2 =
            prefs.getString(
                "wa_type2",
                "none"
            ) ?: "none"

        var matchedPhone = phone1 // Default nya SIM 1
        
        if (pkg == "com.whatsapp") {
            // Cek nomor mana yang WA biasa
            if (waType1 == "personal") {
                matchedPhone = phone1
            } else if (waType2 == "personal") {
                matchedPhone = phone2
            }
        } else if (pkg == "com.whatsapp.w4b") {
            // Cek nomor mana yang WA Business
            if (waType1 == "business") {
                matchedPhone = phone1
            } else if (waType2 == "business") {
                matchedPhone = phone2
            }
        } else {
            // Cek nomor mana yang dapat SMS berdasarkan SIM Slot
            if (simSlot == 1) {
                matchedPhone = phone2
            } else {
                matchedPhone = phone1
            }
        }

        if (matchedPhone.isBlank()) {
            matchedPhone = phone1
        }

        executor.execute {

            try {

                /*
                 * Format:
                 * deviceId|phone|title|text|packageName|postedAt
                 *
                 * Contoh:
                 * ANDROID-001|628123456789|WhatsApp|Your OTP is 123456|com.whatsapp|1780000000000
                 *
                 * Data inilah yang ditandatangani oleh private key.
                 */
                val dataToSign =
                    buildCanonicalData(
                        deviceId = deviceId,
                        phone = matchedPhone,
                        title = title,
                        text = text,
                        packageName = pkg,
                        postedAt = postedAt
                    )

                /*
                 * Private key hanya digunakan secara lokal
                 * untuk membuat signature.
                 *
                 * Private key TIDAK pernah dikirim ke server.
                 */
                val signature =
                    signData(
                        data = dataToSign,
                        privateKeyBase64 = privateKey
                    )

                val body =
                    JSONObject().apply {
                        put("deviceId", deviceId)
                        put("phone", matchedPhone)
                        put("title", title)
                        put("text", text)
                        put("packageName", pkg)
                        put("postedAt", postedAt)
                        put("signature", signature)
                    }.toString()

                val conn =
                    (
                        URL(serverUrl)
                            .openConnection()
                            as HttpURLConnection
                        ).apply {
                        requestMethod = "POST"
                        doOutput = true
                        connectTimeout = 10000
                        readTimeout = 10000
                        setRequestProperty(
                            "Content-Type",
                            "application/json"
                        )
                    }

                conn.outputStream.use {
                    os: OutputStream ->
                    os.write(
                        body.toByteArray(
                            Charsets.UTF_8
                        )
                    )
                }
                val code = conn.responseCode

                Log.d(
                    TAG,
                    "Forwarded → HTTP $code | Device: $deviceId | Phone: ${maskPhone(matchedPhone)}"
                )
                conn.disconnect()
            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "Forward failed: ${e.message}",
                    e
                )
            }
        }
    }

    /**
     * Menyamarkan nomor HP sebelum ditulis ke logcat.
     *
     * Logcat bisa dibaca lewat USB debugging dan ikut masuk ke bug report,
     * jadi nomor lengkap tidak boleh muncul di sana. Empat digit awal dan
     * tiga digit akhir cukup untuk membedakan SIM saat debugging.
     *
     * Contoh: 081234567890 → 0812*****890
     */
    private fun maskPhone(phone: String): String {
        if (phone.length <= 7) {
            return "*".repeat(phone.length)
        }

        return phone.take(4) +
            "*".repeat(phone.length - 7) +
            phone.takeLast(3)
    }

    private fun buildCanonicalData(
        deviceId: String,
        phone: String,
        title: String,
        text: String,
        packageName: String,
        postedAt: Long
    ): String {

        return listOf(
            deviceId,
            phone,
            title,
            text,
            packageName,
            postedAt.toString()
        ).joinToString("|")
    }

    private fun signData(
        data: String,
        privateKeyBase64: String
    ): String {

        val privateKeyBytes =
            Base64.getDecoder().decode(
                privateKeyBase64
            )

        val keySpec =
            PKCS8EncodedKeySpec(
                privateKeyBytes
            )

        val keyFactory =
            KeyFactory.getInstance("EC")

        val privateKey: PrivateKey =
            keyFactory.generatePrivate(
                keySpec
            )

        val signer =
            Signature.getInstance(
                "SHA256withECDSA"
            )

        signer.initSign(
            privateKey
        )

        signer.update(
            data.toByteArray(
                Charsets.UTF_8
            )
        )

        return Base64.getEncoder()
            .encodeToString(
                signer.sign()
            )
    }

    companion object {
        private const val TAG =
            "OtpForwarder"

        const val PREFS =
            "otp_forwarder_prefs"

        /**
         * Path ingest di OTP Webportal.
         *
         * Webportal berada di belakang Apps Gateway, dan gateway mewajibkan
         * login untuk semua path KECUALI yang berada di bawah prefix
         * `/dangerously-skip-login/`. Forwarder ini tidak memegang sesi
         * gateway — bekalnya hanya header `x-ingest-token` — sehingga POST ke
         * path lama `/ingest` akan dibelokkan ke halaman login gateway dan
         * tidak pernah sampai ke server.
         */
        const val INGEST_PATH =
            "/dangerously-skip-login/ingest"

        private const val LEGACY_INGEST_PATH =
            "/ingest"

        /**
         * Mengembalikan Server URL yang menunjuk path ingest yang benar.
         *
         * Perangkat yang sudah terpasang menyimpan Server URL berakhiran
         * `/ingest` di SharedPreferences. Mengganti teks contoh di layar
         * konfigurasi tidak mengubah nilai yang sudah tersimpan itu, jadi
         * penyesuaiannya dikerjakan di sini juga — kalau hanya di layar
         * konfigurasi, OTP dari perangkat yang tidak pernah dibuka lagi
         * berhenti masuk begitu gateway dipasang.
         *
         * Urutan pemeriksaan penting: path baru juga berakhiran `/ingest`,
         * jadi memeriksa path lama lebih dulu akan menghasilkan
         * `/dangerously-skip-login/dangerously-skip-login/ingest`.
         */
        /**
         * Host yang boleh dihubungi lewat http, dan hanya di build debug:
         * alamat host dari dalam emulator Android Studio (AVD). Harus sama
         * dengan domain-config di src/debug/res/xml/network_security_config.xml.
         */
        private val DEV_CLEARTEXT_HOSTS =
            setOf(
                "10.0.2.2",
                "localhost",
                "127.0.0.1"
            )

        fun isDebuggable(
            context: Context
        ): Boolean =
            (context.applicationInfo.flags and
                ApplicationInfo.FLAG_DEBUGGABLE) != 0

        /**
         * Server URL hanya diterima bila https.
         *
         * Pengecualian satu-satunya: http ke host emulator pada build
         * debug, supaya pengembangan di AVD tetap jalan. APK debug yang
         * terpasang di perangkat produksi tetap tidak bisa mengirim http
         * ke host lain.
         */
        fun isAllowedIngestUrl(
            url: String,
            debuggable: Boolean
        ): Boolean {
            val uri =
                try {
                    URI(url)
                } catch (e: Exception) {
                    return false
                }

            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase() ?: return false

            if (scheme == "https") {
                return true
            }

            return scheme == "http" &&
                debuggable &&
                host in DEV_CLEARTEXT_HOSTS
        }

        fun resolveIngestUrl(
            rawUrl: String
        ): String {
            val url =
                rawUrl
                    .trim()
                    .trimEnd('/')
            if (url.isEmpty()) {
                return url
            }

            if (url.endsWith(INGEST_PATH)) {
                return url
            }

            if (url.endsWith(LEGACY_INGEST_PATH)) {
                return url.removeSuffix(
                    LEGACY_INGEST_PATH
                ) + INGEST_PATH
            }
            return url
        }

        val ALLOWED_PACKAGES =
            setOf(
                // WHATSAPP
                "com.whatsapp",
                "com.whatsapp.w4b",

                // SMS -> Tambah packages baru jika package dibawah tidak mengcover tipe HP lainnya
                "com.android.mms",
                "com.google.android.apps.messaging",
                "com.samsung.android.messaging"
            )
    }
}