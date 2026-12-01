package com.example.viestiilmoitin

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat

class AppNotificationListener : NotificationListenerService() {

    private var lastWhatsAppKey = ""
    private var lastWhatsAppTime = 0L
    private var lastMessengerKey = ""
    private var lastMessengerTime = 0L
    private var lastEmailKey = ""
    private var lastEmailTime = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        val pkg = sbn.packageName ?: return
        val notification = sbn.notification ?: return

        // 1. Ohitetaan taustatoiminnot (kuten puhelut, lataukset) ja ryhmäkoonnit
        if (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        // 2. Ohitetaan vain täysin piilotetut/minimaaliset ilmoitukset (IMPORTANCE_MIN / IMPORTANCE_NONE).
        // IMPORTANCE_LOW päästetään läpi, koska sovellukset käyttävät sitä usein jatkoviesteissä tai hiljaisemmissa kanavissa.
        val ranking = Ranking()
        if (currentRanking != null && currentRanking.getRanking(sbn.key, ranking)) {
            if (ranking.importance < NotificationManager.IMPORTANCE_LOW &&
                ranking.importance != NotificationManager.IMPORTANCE_UNSPECIFIED
            ) {
                return
            }
        }

        val currentTime = System.currentTimeMillis()
        val prefs = getSharedPreferences("Asetukset", Context.MODE_PRIVATE)
        val isEnabled = prefs.getBoolean("app_enabled", true)
        if (!isEnabled) {
            return
        }

        var kuulutusTeksti: String? = null
        var logiNimi: String? = null
        var sovelluksenNimi: String? = null

        // 1. WHATSAPP
        if (pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b") {
            if (!prefs.getBoolean("enabled_whatsapp", true)) return
            if (onkoJarjestelmaTaiTarkistusIlmoitus(notification)) return
            val baseText = prefs.getString("whatsapp_text", "WHATSUP VIESTI") ?: "WHATSUP VIESTI"
            val lahettaja = etsiViestinLahettaja(notification)
            val ehdokas = if (lahettaja.isNotEmpty()) "$baseText $lahettaja".trim() else baseText
            val msgKey = "${sbn.key}|$ehdokas"

            if (msgKey != lastWhatsAppKey || currentTime - lastWhatsAppTime > 1500) {
                lastWhatsAppKey = msgKey
                lastWhatsAppTime = currentTime
                kuulutusTeksti = ehdokas
                logiNimi = if (lahettaja.isNotEmpty()) lahettaja else "Tuntematon"
                sovelluksenNimi = "WhatsApp"
            }
        }
        // 2. MESSENGER
        else if (pkg == "com.facebook.orca" || pkg == "com.facebook.mlite") {
            if (!prefs.getBoolean("enabled_messenger", true)) return
            if (onkoJarjestelmaTaiTarkistusIlmoitus(notification)) return
            val baseText = prefs.getString("messenger_text", "MESSENGER VIESTI") ?: "MESSENGER VIESTI"
            val lahettaja = etsiViestinLahettaja(notification)
            val ehdokas = if (lahettaja.isNotEmpty()) "$baseText $lahettaja".trim() else baseText
            val msgKey = "${sbn.key}|$ehdokas"

            if (msgKey != lastMessengerKey || currentTime - lastMessengerTime > 1500) {
                lastMessengerKey = msgKey
                lastMessengerTime = currentTime
                kuulutusTeksti = ehdokas
                logiNimi = if (lahettaja.isNotEmpty()) lahettaja else "Tuntematon"
                sovelluksenNimi = "Messenger"
            }
        }
        // 3. SÄHKÖPOSTI (Gmail, Outlook, Samsung Mail, Proton, Yahoo jne.)
        else if (onkoSahkoposti(pkg, notification)) {
            if (!prefs.getBoolean("enabled_email", true)) return
            val emailPrefix = prefs.getString("email_text", "SÄHKÖPOSTI") ?: "SÄHKÖPOSTI"
            val lahettaja = etsiSahkopostinLahettaja(notification)
            val ehdokas = if (lahettaja.isNotEmpty()) "$emailPrefix $lahettaja".trim() else emailPrefix
            val msgKey = "${sbn.key}|$ehdokas"

            if (msgKey != lastEmailKey || currentTime - lastEmailTime > 1500) {
                lastEmailKey = msgKey
                lastEmailTime = currentTime
                kuulutusTeksti = ehdokas
                logiNimi = if (lahettaja.isNotEmpty()) lahettaja else "Tuntematon"
                sovelluksenNimi = "Sähköposti"
            }
        }

        if (kuulutusTeksti != null) {
            if (logiNimi != null && sovelluksenNimi != null) {
                LogDatabaseHelper(this).lisaaMerkinta(logiNimi, sovelluksenNimi)
            }

            val repeats = prefs.getInt("repeats", 3)
            val intervalMinutes = prefs.getInt("interval", 1) + 1

            val serviceIntent = Intent(this, AlertService::class.java).apply {
                putExtra("MESSAGE", kuulutusTeksti)
                putExtra("REPEATS_LEFT", repeats)
                putExtra("INTERVAL_MINUTES", intervalMinutes)
                putExtra("SENDER", pkg)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        super.onNotificationRemoved(sbn, rankingMap, reason)
        if (!AlertService.isRunning) return

        // Lopetetaan toistohälytys vain, jos käyttäjä oikeasti avasi tai pyyhkäisi ilmoituksen pois.
        // Jos sovellus itse päivitti/korvasi ilmoituksen (REASON_APP_CANCEL ym.), ei katkaista kuulutusta.
        val kayttajaKuittasi = reason == REASON_CLICK ||
            reason == REASON_CANCEL ||
            reason == REASON_CANCEL_ALL
        if (!kayttajaKuittasi) return

        val pkg = sbn?.packageName ?: return
        val notification = sbn.notification
        val onViestiSovellus = pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b" ||
            pkg == "com.facebook.orca" || pkg == "com.facebook.mlite" ||
            (notification != null && onkoSahkoposti(pkg, notification))
        if (onViestiSovellus) {
            val stopIntent = Intent(this, AlertService::class.java).apply {
                action = "KUITTAA"
            }
            startService(stopIntent)
        }
    }

    private fun etsiViestinLahettaja(notification: Notification): String {
        val extras = notification.extras ?: return ""

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val titleBig = extras.getCharSequence("android.title.big")?.toString()?.trim() ?: ""

        val candidate = when {
            title.isNotEmpty() && !onkoYleisOtsikko(title) -> title
            titleBig.isNotEmpty() && !onkoYleisOtsikko(titleBig) -> titleBig
            else -> title
        }

        val siistitty = siistiLahettajanNimi(candidate)
        val lower = siistitty.lowercase()
        if (lower == "messenger" || lower == "facebook messenger" || lower == "whatsapp" || lower == "whatsapp business") {
            return ""
        }
        return siistitty
    }

    private fun etsiSahkopostinLahettaja(notification: Notification): String {
        val extras = notification.extras ?: return ""

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val titleBig = extras.getCharSequence("android.title.big")?.toString()?.trim() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
        val bigText = extras.getCharSequence("android.bigText")?.toString()?.trim() ?: ""

        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        if (lines != null && lines.isNotEmpty()) {
            val latest = lines.lastOrNull()?.toString()?.trim() ?: ""
            if (latest.isNotEmpty()) {
                val candidate = latest.split(":", "—", "-").firstOrNull()?.trim() ?: ""
                if (candidate.isNotEmpty() && !onkoYleisOtsikko(candidate)) {
                    return siistiLahettajanNimi(candidate)
                }
            }
        }

        val candidate = when {
            title.isNotEmpty() && !onkoYleisOtsikko(title) -> title
            titleBig.isNotEmpty() && !onkoYleisOtsikko(titleBig) -> titleBig
            text.isNotEmpty() && !onkoYleisOtsikko(text) -> {
                if (text.contains(":")) text.substringBefore(":").trim() else text
            }
            bigText.isNotEmpty() && !onkoYleisOtsikko(bigText) -> {
                if (bigText.contains(":")) bigText.substringBefore(":").trim() else bigText
            }
            title.isNotEmpty() -> title
            else -> ""
        }

        return siistiLahettajanNimi(candidate)
    }

    private fun onkoJarjestelmaTaiTarkistusIlmoitus(notification: Notification): Boolean {
        val cat = notification.category
        if (cat == Notification.CATEGORY_SERVICE ||
            cat == Notification.CATEGORY_PROGRESS ||
            cat == Notification.CATEGORY_STATUS ||
            cat == Notification.CATEGORY_SYSTEM
        ) {
            return true
        }

        val extras = notification.extras ?: return true
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.lowercase() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()?.lowercase() ?: ""
        val bigText = extras.getCharSequence("android.bigText")?.toString()?.trim()?.lowercase() ?: ""
        val combinedText = "$text $bigText".trim()

        if (title.isEmpty() && combinedText.isEmpty()) return true

        val tarkistusSanat = listOf(
            "tarkistetaan uusia viestejä",
            "tarkistetaan viestejä",
            "tarkistetaan",
            "checking for new messages",
            "checking for messages",
            "odotetaan viestejä",
            "waiting for new messages",
            "synkronoidaan",
            "syncing",
            "yhdistetään",
            "connecting",
            "varmuuskopio",
            "backup",
            "keskusteluikkuna",
            "chat head"
        )
        if (tarkistusSanat.any { combinedText.contains(it) || title.contains(it) }) {
            return true
        }

        // Jos otsikko on pelkästään sovelluksen oma nimi ("Messenger" / "WhatsApp") ilman oikeaa viestisisältöä
        val onSovelluksenOmaNimi = title == "messenger" ||
            title == "facebook messenger" ||
            title == "whatsapp" ||
            title == "whatsapp business"
        if (onSovelluksenOmaNimi && combinedText.isEmpty()) {
            return true
        }

        return false
    }

    private fun onkoYleisOtsikko(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("uutta viestiä") ||
               lower.contains("uusi viesti") ||
               lower.contains("new message") ||
               lower.contains("unread") ||
               lower.contains("messages")
    }

    private fun siistiLahettajanNimi(raw: String): String {
        var s = raw.trim()
        if (s.contains("<")) {
            s = s.substringBefore("<").trim()
        }
        if (s.contains("(")) {
            s = s.substringBefore("(").trim()
        }
        if (s.isEmpty() && raw.contains("@")) {
            s = raw.substringBefore("@").replace(".", " ").trim()
        }
        return s.ifEmpty { raw }
    }

    private fun onkoSahkoposti(pkg: String, notification: Notification): Boolean {
        val p = pkg.lowercase()
        // Ei Google Play -palveluita (com.google.android.gms) eikä muita sovelluksia, joiden nimessä sattuu olemaan "gm"
        if (p == "com.google.android.gms") return false
        if (p == "com.google.android.gm" ||
            p == "com.google.android.apps.gmail" ||
            p.startsWith("com.microsoft.office.outlook") ||
            p.contains("email") ||
            p.endsWith(".mail") ||
            p.contains(".mail.") ||
            p.contains("protonmail") ||
            p.contains("proton.mail") ||
            p.contains("fsck.k9") ||
            p.contains("thunderbird") ||
            p.contains("yahoo.mobile.client.android.mail") ||
            p.contains("android.gm")
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            if (notification.category == Notification.CATEGORY_EMAIL) {
                return true
            }
        }
        return false
    }
}
