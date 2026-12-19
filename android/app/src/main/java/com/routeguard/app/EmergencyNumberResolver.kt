package com.routeguard.app

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

object EmergencyCountryDetector {
    fun suggestedCountry(context: Context): String {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        return EmergencyNumberResolver.resolveCountry(
            telephony?.networkCountryIso,
            telephony?.simCountryIso,
            Locale.getDefault().country,
        )
    }
}

object EmergencyNumberResolver {
    internal fun resolveCountry(networkCountry: String?, simCountry: String?, localeCountry: String?): String {
        val country = sequenceOf(networkCountry, simCountry, localeCountry)
            .firstOrNull { !it.isNullOrBlank() }
            ?.uppercase(Locale.US)
        return if (country == "IN") "IN" else "US"
    }

    fun numberFor(countryCode: String): String = if (countryCode.equals("IN", ignoreCase = true)) "112" else "911"
}
