package it.iaco.lifelog

import android.content.Context
import android.content.SharedPreferences

/** Impostazioni e stato persistente (sopravvive se Samsung uccide l'app). */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("lifelog", Context.MODE_PRIVATE)

    /** L'utente vuole che la registrazione sia attiva. */
    var recordingWanted: Boolean
        get() = sp.getBoolean("recording_wanted", false)
        set(v) = sp.edit().putBoolean("recording_wanted", v).apply()

    /** Ultimo segnale di vita del servizio di registrazione (ms epoch). */
    var lastHeartbeat: Long
        get() = sp.getLong("last_heartbeat", 0L)
        set(v) = sp.edit().putLong("last_heartbeat", v).apply()

    /** Quando Iaco ha fermato la registrazione a mano (ms epoch), 0 se non è ferma. */
    var stoppedAt: Long
        get() = sp.getLong("stopped_at", 0L)
        set(v) = sp.edit().putLong("stopped_at", v).apply()

    /** Trascrivi solo quando il telefono è in carica. */
    var onlyWhileCharging: Boolean
        get() = sp.getBoolean("only_charging", true)
        set(v) = sp.edit().putBoolean("only_charging", v).apply()

    /** Carica minima (in carica) prima di iniziare a trascrivere. 0 = non aspettare. */
    var minChargePercent: Int
        get() = sp.getInt("min_charge", 80)
        set(v) = sp.edit().putInt("min_charge", v).apply()

    /**
     * Temperatura batteria oltre la quale ci si ferma (gradi C). Era 37,5: il 30/11 in carica la batteria
     * stava a 37,6 e la coda non andava avanti. Le batterie al litio reggono bene fino a 40-45 °C.
     */
    var maxBatteryTemp: Float
        get() = sp.getFloat("max_temp", 40f)
        set(v) = sp.edit().putFloat("max_temp", v).apply()

    /** Trascrizione forzata da Iaco: continua anche senza carica finché non finisce o lui la ferma. */
    var forceTranscribe: Boolean
        get() = sp.getBoolean("force_transcribe", false)
        set(v) = sp.edit().putBoolean("force_transcribe", v).apply()

    /** Ultimo messaggio di stato della trascrizione, da mostrare in app. */
    /** Ultimo pezzo trascritto (ms epoch): per capire da GitHub se la coda è ferma. */
    var lastTranscribedAt: Long
        get() = sp.getLong("last_transcribed_at", 0L)
        set(v) = sp.edit().putLong("last_transcribed_at", v).apply()

    var transcribeStatus: String
        get() = sp.getString("transcribe_status", "") ?: ""
        set(v) = sp.edit().putString("transcribe_status", v).apply()

    var engine: Engine
        get() = runCatching { Engine.valueOf(sp.getString("engine", Engine.AUTO.name)!!) }.getOrDefault(Engine.AUTO)
        set(v) = sp.edit().putString("engine", v.name).apply()

    var onboardingDone: Boolean
        get() = sp.getBoolean("onboarding_done", false)
        set(v) = sp.edit().putBoolean("onboarding_done", v).apply()
}
