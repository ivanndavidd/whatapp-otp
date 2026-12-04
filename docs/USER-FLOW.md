# Alur Penggunaan — WA OTP Forwarder (Android)

Dokumen ini menjelaskan cara memasang, memasangkan (pairing), dan memakai aplikasi forwarder di
HP toko, lengkap dengan diagram sequence untuk setiap alur. Sisi portal (admin, PIC toko, reveal OTP)
dijelaskan di repo `gdncomm-ops/otp-webportal`, file `docs/USER-FLOW.md`.

## 1. Ringkasan

Forwarder adalah aplikasi Android yang membaca notifikasi WhatsApp, WhatsApp Business, dan SMS di HP
toko, lalu meneruskannya ke endpoint ingest OTP Webportal. Setiap kiriman ditandatangani dengan private
key milik HP itu (ECDSA P-256), sehingga portal bisa memastikan kiriman benar berasal dari HP yang
terdaftar.

| Peran | Yang dilakukan |
|---|---|
| **Admin portal** | Mendaftarkan device di Kelola Perangkat dan menampilkan QR pairing |
| **Petugas pemasang** | Memasang APK, scan QR, mengisi nomor SIM, memberi izin akses notifikasi |
| **HP forwarder** | Meneruskan notifikasi secara otomatis, tanpa interaksi |

## 2. Prasyarat

- **HP fisik**, satu HP per toko. Menjalankan Android di dalam container tidak didukung dan tidak
  boleh di-deploy.
- **Kunci layar wajib** (PIN, pola, password, atau biometrik). Tanpa kunci layar, layar konfigurasi
  menolak dibuka.
- **Koneksi internet.** HP tidak butuh VPN, karena endpoint ingest adalah satu-satunya alamat portal
  yang publik.
- **HTTPS saja.** Server URL `http://` ditolak di semua build, termasuk build debug.
- **Jam otomatis aktif.** Portal menolak kiriman yang waktunya selisih lebih dari 5 menit dari jam
  server.
- Device sudah didaftarkan admin di portal (lihat langkah 3).

## 3. Pemasangan dan pairing

```mermaid
sequenceDiagram
    autonumber
    actor A as Admin portal
    participant W as OTP Webportal
    actor T as Petugas pemasang
    participant HP as Aplikasi forwarder
    participant OS as Android (keyguard)

    A->>W: Kelola Perangkat, Tambah, isi Device ID
    W-->>A: QR "deviceId|privateKey|ingestUrl" (tampil sekali)
    T->>HP: Buka aplikasi
    HP->>OS: Minta konfirmasi kunci layar
    alt HP tanpa kunci layar
        OS-->>HP: isDeviceSecure = false
        HP-->>T: Dialog "Kunci layar diperlukan", aplikasi ditutup
    else PIN/pola/biometrik benar
        OS-->>HP: OK
        HP-->>T: Layar konfigurasi
    end
    T->>HP: Tekan "Scan QR Code", arahkan ke QR di layar admin
    HP->>HP: Pisah QR menjadi 3 bagian, cek Server URL wajib https
    alt QR lama (2 bagian) atau URL bukan https
        HP-->>T: Toast QR tidak valid, minta buat ulang device
    else QR valid
        HP-->>T: Device ID, Private Key, Server URL terisi (read-only)
    end
    T->>HP: Isi nomor SIM 1 (dan SIM 2 bila ada) + jenis akun WA
    T->>HP: Tekan "Simpan"
    T->>HP: Tekan "Beri Izin Notification Access", aktifkan WA OTP Forwarder
    A->>W: Tutup modal QR (private key hilang dari browser)
```

### Mengisi nomor SIM

| Field | Isi |
|---|---|
| SIM 1: Nomor HP | Nomor toko di SIM 1, **sama persis** dengan nomor di Kelola Toko portal. Format `0812…`, `62812…`, atau `+62812…` semua diterima |
| Akun WhatsApp di SIM 1 | `WA Biasa`, `WA Business`, atau `None` |
| SIM 2: Nomor HP | Opsional, untuk HP dual SIM |
| Akun WhatsApp di SIM 2 | Sama seperti SIM 1 |

Server URL, Device ID, dan Private Key **tidak bisa diketik**. Ketiganya hanya bisa diisi dari QR
Kelola Perangkat, supaya HP tidak bisa diarahkan ke server lain.

## 4. Meneruskan OTP (otomatis)

```mermaid
sequenceDiagram
    autonumber
    participant APP as WhatsApp / SMS
    participant L as OtpNotificationListener
    participant P as SharedPreferences
    participant S as Endpoint ingest (HTTPS, publik)

    APP->>L: Notifikasi baru (onNotificationPosted)
    L->>L: Abaikan bila paket bukan WA, WA Business, atau aplikasi SMS
    L->>L: Abaikan bila teks kosong
    L->>P: Baca Server URL, Device ID, private key, nomor SIM
    L->>L: Tolak bila Server URL bukan https
    L->>L: Tentukan nomor toko:<br/>WA Biasa / WA Business menurut jenis akun,<br/>SMS menurut slot SIM
    L->>L: Tanda tangani "deviceId|phone|title|text|packageName|postedAt"<br/>dengan SHA256withECDSA
    L->>S: POST JSON + signature (timeout 10 detik)
    alt 200
        S-->>L: {ok: true}
    else 401 / 409 / 429 / gagal jaringan
        S-->>L: Kode error
        Note over L: Hanya ditulis ke logcat (nomor disamarkan).<br/>Tidak ada pengiriman ulang otomatis
    end
```

- Forwarder meneruskan **semua** notifikasi dari aplikasi yang didukung. Penyaringan OTP (kata kunci
  `otp`, `kode`, `code`, `verifikasi`, `pin`, …) dilakukan di server.
- Private key hanya dipakai di HP untuk membuat signature dan tidak pernah dikirim ke server.
- Paket yang didukung: `com.whatsapp`, `com.whatsapp.w4b`, `com.android.mms`,
  `com.google.android.apps.messaging`, `com.samsung.android.messaging`.

## 5. Membuka konfigurasi lagi

```mermaid
sequenceDiagram
    autonumber
    actor T as Petugas
    participant HP as Aplikasi forwarder
    participant OS as Android (keyguard)

    T->>HP: Buka aplikasi lagi, atau kembali dari aplikasi lain
    HP->>HP: Status terbuka direset setiap kali aplikasi ke latar belakang<br/>(kecuali ke scanner QR / setelan Notification Access)
    HP->>OS: Minta konfirmasi kunci layar lagi
    alt Dibatalkan atau salah
        OS-->>HP: Ditolak
        HP-->>T: Aplikasi ditutup
    else Benar
        OS-->>HP: OK
        HP-->>T: Layar konfigurasi
    end
```

Memutar layar tidak meminta kunci layar ulang.

## 6. Ganti HP, HP hilang, atau ganti key

1. Admin menghapus device lama di **Kelola Perangkat**. Kiriman dari key lama langsung ditolak 401.
2. Admin mendaftarkan Device ID baru dan menampilkan QR baru.
3. Ulangi langkah 3 di HP pengganti.

Device yang dipasang dengan QR versi lama (tanpa Server URL) tetap memakai URL yang tersimpan. Untuk
pairing ulang, buat device baru agar QR berisi 3 bagian.

## 7. Troubleshooting

Log dibaca lewat `adb logcat -s OtpForwarder` (nomor HP disamarkan, misalnya `0812*****890`).

| Gejala / log | Penyebab | Tindakan |
|---|---|---|
| Dialog "Kunci layar diperlukan" | HP tanpa kunci layar | Aktifkan PIN/pola/password di Setelan Android |
| "QR versi lama tanpa Server URL" | QR dari portal versi lama | Admin hapus dan buat ulang device |
| "Server URL harus https://" | `INGEST_PUBLIC_URL` portal salah | DevOps memperbaiki env portal, lalu buat ulang device |
| `Forward dibatalkan: Server URL bukan https` | URL tersimpan dari instalasi lama | Scan ulang QR baru |
| `HTTP 401` | Device dihapus, key salah, atau jam HP selisih lebih dari 5 menit | Aktifkan jam otomatis, atau pairing ulang |
| `HTTP 409` | Kiriman yang sama sudah diterima | Normal |
| `HTTP 429` | Rate limit di server | Laporkan bila berulang, karena OTP saat itu hilang |
| `HTTP 200` tapi OTP tidak muncul di portal | Nomor SIM tidak sama dengan nomor toko, atau pesan tanpa kata kunci OTP | Samakan nomor di aplikasi dan di Kelola Toko |
| Tidak ada log sama sekali | Izin Notification Access dicabut, atau aplikasi dimatikan sistem | Beri izin ulang, matikan optimasi baterai untuk aplikasi ini |
