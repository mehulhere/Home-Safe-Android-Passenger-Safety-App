package com.routeguard.app.evidence

class EvidenceCapturePolicy(
    private val normalIntervalMillis: Long = 3_000L,
    private val emergencyIntervalMillis: Long = 2_000L,
) {
    private var lastAnalysisAtMillis: Long? = null

    fun shouldAnalyze(nowMillis: Long, emergencyMode: Boolean): Boolean {
        val previousAnalysisAt = lastAnalysisAtMillis
        val interval = if (emergencyMode) emergencyIntervalMillis else normalIntervalMillis
        if (previousAnalysisAt != null && nowMillis - previousAnalysisAt < interval) return false
        lastAnalysisAtMillis = nowMillis
        return true
    }
}
