package com.waotp.forwarder

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.waotp.scanner.QRCodeScanner

/**
 * Layar konfigurasi aplikasi.
 *
 * Digunakan untuk mengatur:
 * - Server URL
 * - Nomor telepon SIM 1 dan SIM 2
 * - Jenis akun WhatsApp pada masing-masing SIM
 * - Device ID
 * - Private Key
 *
 * Layar ini juga menyediakan tombol untuk membuka pengaturan
 * Notification Access agar NotificationListenerService dapat
 * membaca notifikasi.
 */
class MainActivity : AppCompatActivity() {

    /*
     * Layar konfigurasi dikunci dengan kunci layar HP (Finding 6).
     *
     * Siapa pun yang memegang HP toko bisa membuka aplikasi ini. Tanpa
     * kunci, dia bisa mengganti Server URL atau memasang ulang pairing
     * dari QR buatannya sendiri, lalu seluruh OTP toko itu mengalir ke
     * server lain tanpa ada yang tahu. Karena itu form hanya ditampilkan
     * setelah PIN/pola/sandi HP dikonfirmasi, dan dikunci lagi setiap kali
     * aplikasi ditinggalkan.
     */
    private var unlocked = false

    /*
     * true saat layar ini sendiri membuka activity lain (scanner QR,
     * pengaturan Notification Access). Kembali dari sana tidak perlu
     * konfirmasi ulang.
     */
    private var internalNavigation = false

    /*
     * true selama layar PIN sistem sedang terbuka dan hasilnya belum
     * diterima. Saat layar PIN ditutup, Android memanggil onRestart LEBIH
     * DULU daripada callback hasilnya; tanpa penanda ini onRestart melihat
     * unlocked=false lalu membuka layar PIN lagi, dan PIN yang benar tidak
     * pernah membuka form.
     */
    private var awaitingUnlock = false

    private val unlockLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            awaitingUnlock = false

            if (result.resultCode == RESULT_OK) {
                unlocked = true
                showConfigForm()
            } else {
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Rotasi layar membuat ulang activity; status terbuka dipertahankan.
        unlocked =
            savedInstanceState?.getBoolean(
                KEY_UNLOCKED,
                false
            ) ?: false

        awaitingUnlock =
            savedInstanceState?.getBoolean(
                KEY_AWAITING_UNLOCK,
                false
            ) ?: false

        if (unlocked) {
            showConfigForm()
        } else if (awaitingUnlock) {
            // Layar PIN masih terbuka (mis. layar diputar saat PIN diminta);
            // hasilnya tetap dikirim ke instance ini, jadi jangan minta lagi.
            setContentView(View(this))
        } else {
            requestUnlock()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(
            KEY_UNLOCKED,
            unlocked
        )
        outState.putBoolean(
            KEY_AWAITING_UNLOCK,
            awaitingUnlock
        )
    }

    override fun onStop() {
        super.onStop()

        if (!isChangingConfigurations && !internalNavigation) {
            unlocked = false
        }
    }

    override fun onRestart() {
        super.onRestart()
        internalNavigation = false

        if (!unlocked && !awaitingUnlock) {
            requestUnlock()
        }
    }

    /**
     * Meminta konfirmasi kunci layar HP sebelum form ditampilkan.
     *
     * HP tanpa kunci layar tidak bisa membuka konfigurasi sama sekali:
     * tanpa kunci layar tidak ada yang bisa dikonfirmasi, dan membuka form
     * begitu saja berarti celahnya tetap ada.
     */
    private fun requestUnlock() {

        if (awaitingUnlock) return

        // Sembunyikan form selama menunggu konfirmasi.
        setContentView(
            View(this)
        )

        val keyguard =
            getSystemService(
                KeyguardManager::class.java
            )

        if (keyguard == null || !keyguard.isDeviceSecure) {

            AlertDialog.Builder(this)
                .setTitle("Kunci layar diperlukan")
                .setMessage(
                    "Pasang PIN, pola, atau sandi di HP ini terlebih dahulu. " +
                        "Konfigurasi forwarder hanya bisa dibuka setelah kunci layar dikonfirmasi."
                )
                .setCancelable(false)
                .setPositiveButton("Tutup") { _, _ ->
                    finish()
                }
                .show()

            return
        }

        // createConfirmDeviceCredentialIntent deprecated sejak API 29, tapi
        // masih berfungsi dan satu-satunya pilihan untuk minSdk 24 tanpa
        // menambah dependency androidx.biometric.
        @Suppress("DEPRECATION")
        val intent =
            keyguard.createConfirmDeviceCredentialIntent(
                "Buka konfigurasi forwarder",
                "Masukkan PIN, pola, atau sandi HP"
            )

        if (intent == null) {
            finish()
            return
        }

        awaitingUnlock = true
        unlockLauncher.launch(intent)
    }

    private fun showConfigForm() {
        setContentView(R.layout.activity_main)

        /*
         * SharedPreferences digunakan untuk menyimpan konfigurasi
         * aplikasi agar tetap tersedia setelah aplikasi ditutup
         * atau device melakukan restart.
         *
         * PREFS yang digunakan sama dengan PREFS milik
         * OtpNotificationListener.
         */
        val prefs = getSharedPreferences(
            OtpNotificationListener.PREFS,
            MODE_PRIVATE
        )

        // Input Server URL
        val urlInput = findViewById<EditText>(
            R.id.serverUrl
        )

        // Konfigurasi SIM 1
        val phone1Input = findViewById<EditText>(
            R.id.phone1
        )

        val waGroup1 = findViewById<RadioGroup>(
            R.id.waGroup1
        )

        // Konfigurasi SIM 2
        val phone2Input = findViewById<EditText>(
            R.id.phone2
        )

        val waGroup2 = findViewById<RadioGroup>(
            R.id.waGroup2
        )

        // Identitas device yang sudah didaftarkan di website OTP
        val deviceIdInput = findViewById<EditText>(
            R.id.deviceId
        )

        /*
         * Private key digunakan oleh device untuk membuat
         * digital signature sebelum mengirim notifikasi ke server.
         *
         * Private key tidak dikirim ke server.
         */
        val privateKeyInput = findViewById<EditText>(
            R.id.privateKey
        )

        // Tombol untuk membaca Device ID dan Private Key dari QR Code
        val scanPrivateKeyButton = findViewById<Button>(
            R.id.scanPrivateKey
        )

        /*
         * Perangkat yang sudah terpasang mungkin masih menyimpan
         * Server URL lama yang berakhiran `/ingest`.
         *
         * Nilai tersebut disesuaikan ke path baru ketika layar
         * konfigurasi dibuka, kemudian hasilnya langsung disimpan.
         *
         * Dengan begitu, URL yang ditampilkan pada layar dan URL
         * yang benar-benar digunakan oleh aplikasi tetap konsisten.
         */
        val storedUrl = prefs.getString(
            "server_url",
            ""
        ) ?: ""

        val resolvedUrl =
            OtpNotificationListener.resolveIngestUrl(
                storedUrl
            )

        if (resolvedUrl != storedUrl) {

            /*
             * Simpan URL yang sudah disesuaikan agar perangkat
             * tidak perlu melakukan penyesuaian yang sama setiap kali
             * aplikasi dibuka.
             */
            prefs.edit()
                .putString(
                    "server_url",
                    resolvedUrl
                )
                .apply()

            Toast.makeText(
                this,
                "Server URL disesuaikan ke ${OtpNotificationListener.INGEST_PATH}",
                Toast.LENGTH_LONG
            ).show()
        }

        /*
         * Server URL, Device ID, dan Private Key hanya bisa diisi dari QR
         * Kelola Perangkat — tidak bisa diketik. Mengetik URL lain adalah
         * cara paling mudah mengalihkan seluruh OTP toko ke server lain
         * (Finding 6).
         */
        listOf(
            urlInput,
            deviceIdInput,
            privateKeyInput
        ).forEach { input ->
            input.keyListener = null
            input.isFocusable = false
        }

        // Tampilkan konfigurasi yang tersimpan ke dalam form
        urlInput.setText(resolvedUrl)

        phone1Input.setText(
            prefs.getString(
                "phone1",
                ""
            )
        )

        phone2Input.setText(
            prefs.getString(
                "phone2",
                ""
            )
        )

        deviceIdInput.setText(
            prefs.getString(
                "device_id",
                ""
            )
        )

        privateKeyInput.setText(
            prefs.getString(
                "private_key",
                ""
            )
        )

        /*
         * Kembalikan pilihan jenis WhatsApp SIM 1
         * berdasarkan konfigurasi yang sebelumnya disimpan.
         */
        setWaRadioSelection(
            waGroup1,
            prefs.getString(
                "wa_type1",
                "none"
            ),
            isSim1 = true
        )

        /*
         * Kembalikan pilihan jenis WhatsApp SIM 2
         * berdasarkan konfigurasi yang sebelumnya disimpan.
         */
        setWaRadioSelection(
            waGroup2,
            prefs.getString(
                "wa_type2",
                "none"
            ),
            isSim1 = false
        )

        // =========================================================
        // PEMBACAAN QR CODE
        // =========================================================

        scanPrivateKeyButton.setOnClickListener {

            /*
             * QR Code yang dibuat oleh website menggunakan format:
             *
             * deviceId|privateKey|serverUrl
             *
             * Contoh:
             *
             * ANDROID-001|MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEH...|https://<host>/dangerously-skip-login/ingest
             *
             * Ketiganya digabungkan supaya operator tidak perlu
             * mengetik apa pun: Server URL tidak bisa diisi manual.
             */
            internalNavigation = true

            QRCodeScanner.scan(
                activity = this,

                onSuccess = { scannedText ->

                    /*
                     * Pisahkan isi QR menggunakan karakter `|`.
                     *
                     * `|` digunakan sebagai separator karena karakter
                     * tersebut tidak termasuk dalam alphabet Base64
                     * private key, tidak boleh dipakai di Device ID
                     * (ditolak portal), dan tidak muncul di URL ingest.
                     *
                     * bagian pertama -> Device ID
                     * bagian kedua  -> Private Key
                     * bagian ketiga -> Server URL
                     */
                    val parts = scannedText.split("|")

                    /*
                     * QR lama (Device ID|Private Key) tidak membawa
                     * Server URL, dan URL tidak bisa diketik manual.
                     */
                    if (parts.size == 2) {

                        Toast.makeText(
                            this,
                            "QR versi lama tanpa Server URL. Buat ulang device di Kelola Perangkat.",
                            Toast.LENGTH_LONG
                        ).show()

                        return@scan
                    }

                    if (parts.size != 3) {

                        Toast.makeText(
                            this,
                            "QR Code tidak valid. Format harus Device ID|Private Key|Server URL.",
                            Toast.LENGTH_LONG
                        ).show()

                        return@scan
                    }

                    val scannedServerUrl =
                        OtpNotificationListener.resolveIngestUrl(
                            parts[2]
                        )

                    if (!OtpNotificationListener.isAllowedIngestUrl(
                            scannedServerUrl
                        )
                    ) {

                        Toast.makeText(
                            this,
                            "QR Code tidak valid. Server URL harus https://",
                            Toast.LENGTH_LONG
                        ).show()

                        return@scan
                    }

                    /*
                     * Ambil Device ID dari bagian pertama.
                     */
                    val scannedDeviceId =
                        parts[0].trim()

                    /*
                     * Ambil private key dari bagian kedua.
                     */
                    val scannedPrivateKey =
                        parts[1].trim()

                    /*
                     * Pastikan kedua nilai benar-benar memiliki isi.
                     */
                    if (
                        scannedDeviceId.isEmpty() ||
                        scannedPrivateKey.isEmpty()
                    ) {

                        Toast.makeText(
                            this,
                            "QR Code tidak valid. Device ID atau Private Key kosong.",
                            Toast.LENGTH_LONG
                        ).show()

                        return@scan
                    }

                    /*
                     * Setelah QR berhasil dibaca, masukkan Device ID
                     * dan Private Key secara otomatis ke form.
                     */
                    deviceIdInput.setText(
                        scannedDeviceId
                    )

                    privateKeyInput.setText(
                        scannedPrivateKey
                    )

                    urlInput.setText(
                        scannedServerUrl
                    )

                    Toast.makeText(
                        this,
                        "Device ID, Private Key, dan Server URL berhasil dibaca dari QR Code. Tekan Save.",
                        Toast.LENGTH_SHORT
                    ).show()
                },

                onError = { exception ->

                    /*
                     * Tampilkan error apabila scanner gagal membaca
                     * atau memproses QR Code.
                     */
                    Toast.makeText(
                        this,
                        "Gagal membaca QR Code: ${exception.message}",
                        Toast.LENGTH_LONG
                    ).show()
                },

                onCanceled = {

                    /*
                     * User menutup scanner tanpa menyelesaikan
                     * proses scanning.
                     *
                     * Tidak perlu melakukan apa-apa.
                     */
                }
            )
        }

        // =========================================================
        // MENYIMPAN KONFIGURASI
        // =========================================================

        findViewById<Button>(
            R.id.save
        ).setOnClickListener {

            /*
             * Ambil jenis akun WhatsApp yang dipilih untuk
             * masing-masing SIM.
             */
            val waType1 = getWaRadioValue(
                waGroup1
            )

            val waType2 = getWaRadioValue(
                waGroup2
            )

            /*
             * Satu jenis akun WhatsApp tidak boleh digunakan
             * pada kedua SIM sekaligus.
             *
             * Contoh yang tidak diperbolehkan:
             *
             * SIM 1 -> WhatsApp Personal
             * SIM 2 -> WhatsApp Personal
             */
            if (
                waType1 != "none" &&
                waType1 == waType2
            ) {

                val errorMsg =
                    if (waType1 == "personal") {

                        "Error: Kedua SIM tidak bisa diset ke WA Biasa secara bersamaan."

                    } else {

                        "Error: Kedua SIM tidak bisa diset ke WA Business secara bersamaan."
                    }

                Toast.makeText(
                    this,
                    errorMsg,
                    Toast.LENGTH_LONG
                ).show()

                return@setOnClickListener
            }

            /*
             * Ambil Device ID dari input.
             *
             * Device ID harus sama dengan ID device yang
             * sudah didaftarkan pada website OTP.
             */
            val deviceId = deviceIdInput.text
                .toString()
                .trim()

            if (deviceId.isEmpty()) {

                deviceIdInput.error =
                    "Scan QR Code dari Kelola Perangkat"

                Toast.makeText(
                    this,
                    "Error: Scan QR Code dari Kelola Perangkat terlebih dahulu.",
                    Toast.LENGTH_LONG
                ).show()

                return@setOnClickListener
            }

            /*
             * Ambil private key dari input.
             *
             * Private key diperoleh dari QR Code yang dibuat
             * oleh website OTP.
             */
            val privateKey = privateKeyInput.text
                .toString()
                .trim()

            if (privateKey.isEmpty()) {

                privateKeyInput.error =
                    "Scan QR Code dari Kelola Perangkat"

                Toast.makeText(
                    this,
                    "Error: Scan QR Code dari Kelola Perangkat terlebih dahulu.",
                    Toast.LENGTH_LONG
                ).show()

                return@setOnClickListener
            }

            /*
             * Server URL wajib https.
             *
             * Request ingest membawa isi pesan, kode OTP, dan signature
             * device. Lewat http, siapa pun di jaringan yang sama bisa
             * membacanya. Hanya https yang diterima
             * (lihat OtpNotificationListener.isAllowedIngestUrl).
             */
            val resolvedServerUrl =
                OtpNotificationListener.resolveIngestUrl(
                    urlInput.text.toString()
                )

            if (!OtpNotificationListener.isAllowedIngestUrl(
                    resolvedServerUrl
                )
            ) {

                urlInput.error =
                    "Server URL harus https:// — scan ulang QR Code"

                Toast.makeText(
                    this,
                    "Error: Server URL tidak valid. Scan ulang QR Code dari Kelola Perangkat.",
                    Toast.LENGTH_LONG
                ).show()

                return@setOnClickListener
            }

            /*
             * Simpan seluruh konfigurasi ke SharedPreferences.
             *
             * Konfigurasi ini nantinya dibaca kembali oleh
             * OtpNotificationListener ketika ada notifikasi baru.
             */
            prefs.edit()

                // Server endpoint yang digunakan untuk mengirim OTP
                .putString(
                    "server_url",
                    resolvedServerUrl
                )

                // Nomor telepon yang digunakan pada SIM 1
                .putString(
                    "phone1",
                    phone1Input.text
                        .toString()
                        .trim()
                )

                // Jenis akun WhatsApp pada SIM 1
                .putString(
                    "wa_type1",
                    waType1
                )

                // Nomor telepon yang digunakan pada SIM 2
                .putString(
                    "phone2",
                    phone2Input.text
                        .toString()
                        .trim()
                )

                // Jenis akun WhatsApp pada SIM 2
                .putString(
                    "wa_type2",
                    waType2
                )

                /*
                 * Device ID digunakan oleh NotificationListener
                 * sebagai identitas device ketika mengirim request.
                 */
                .putString(
                    "device_id",
                    deviceId
                )

                /*
                 * Private key digunakan oleh NotificationListener
                 * untuk membuat ECDSA signature.
                 *
                 * Private key hanya digunakan secara lokal.
                 */
                .putString(
                    "private_key",
                    privateKey
                )

                .apply()

            Toast.makeText(
                this,
                "Saved",
                Toast.LENGTH_SHORT
            ).show()
        }

        // =========================================================
        // NOTIFICATION ACCESS
        // =========================================================

        findViewById<Button>(
            R.id.grantAccess
        ).setOnClickListener {

            /*
             * Buka halaman pengaturan Android untuk memberikan
             * izin Notification Access kepada aplikasi.
             *
             * Tanpa izin ini, NotificationListenerService tidak
             * dapat menerima callback ketika notifikasi masuk.
             */
            internalNavigation = true

            startActivity(
                Intent(
                    Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                )
            )
        }
    }

    /**
     * Mengatur RadioButton WhatsApp berdasarkan nilai konfigurasi
     * yang tersimpan di SharedPreferences.
     *
     * Nilai yang digunakan:
     * - "personal" -> WhatsApp biasa
     * - "business" -> WhatsApp Business
     * - nilai lainnya -> None
     */
    private fun setWaRadioSelection(
        group: RadioGroup,
        value: String?,
        isSim1: Boolean
    ) {

        if (isSim1) {

            when (value) {

                "personal" ->
                    group.check(
                        R.id.waPersonal1
                    )

                "business" ->
                    group.check(
                        R.id.waBiz1
                    )

                else ->
                    group.check(
                        R.id.waNone1
                    )
            }

        } else {

            when (value) {

                "personal" ->
                    group.check(
                        R.id.waPersonal2
                    )

                "business" ->
                    group.check(
                        R.id.waBiz2
                    )

                else ->
                    group.check(
                        R.id.waNone2
                    )
            }
        }
    }

    /**
     * Mengubah pilihan RadioButton menjadi nilai String
     * yang dapat disimpan ke SharedPreferences.
     *
     * Return value:
     * - "personal" -> WhatsApp biasa
     * - "business" -> WhatsApp Business
     * - "none" -> Tidak menggunakan WhatsApp pada SIM tersebut
     */
    private fun getWaRadioValue(
        group: RadioGroup
    ): String {

        return when (group.checkedRadioButtonId) {

            R.id.waPersonal1,
            R.id.waPersonal2 ->
                "personal"

            R.id.waBiz1,
            R.id.waBiz2 ->
                "business"

            else ->
                "none"
        }
    }

    companion object {
        private const val KEY_UNLOCKED = "unlocked"
        private const val KEY_AWAITING_UNLOCK = "awaiting_unlock"
    }
}