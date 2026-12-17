package com.example.rccar

data class Telemetry(
    val distanceCm: Int? = null,
    val gasRaw: Int? = null,
    val tempC: Int? = null,
    val humidityPct: Int? = null,
    val soilPct: Int? = null,
    val servoAngle: Int? = null,
    val raw: String = ""
) {
    companion object {
        fun parse(line: String): Telemetry? {
            val clean = line.trim()
            if (clean.isEmpty()) return null
            val map = mutableMapOf<String, Int>()
            for (part in clean.split(",")) {
                val kv = part.split(":", limit = 2)
                if (kv.size != 2) continue
                val key = kv[0].trim().uppercase()
                val value = kv[1].trim().toIntOrNull() ?: continue
                map[key] = value
            }
            if (map.isEmpty()) return null
            return Telemetry(
                distanceCm = map["D"],
                gasRaw = map["G"],
                tempC = map["T"],
                humidityPct = map["H"],
                soilPct = map["M"],
                servoAngle = map["V"],
                raw = clean
            )
        }
    }
}
