package com.mody.translator

/** What the model heard, and the same thing in the other language. */
data class Reply(val heard: String, val translation: String) {

    /** The translation is spoken in Arabic when most of its letters are Arabic. */
    val isArabic: Boolean
        get() {
            val arabic = translation.count { it in '\u0600'..'\u06FF' }
            val latin = translation.count { it in 'a'..'z' || it in 'A'..'Z' }
            return arabic > latin
        }

    companion object {
        private const val HEARD = "HEARD:"
        private const val OUT = "OUT:"

        /** Returns null when the model reported no speech, or gave no translation. */
        fun parse(raw: String): Reply? {
            val out = raw.lastIndexOf(OUT)
            if (out < 0) return null
            val translation = raw.substring(out + OUT.length).trim().trim('`').trim()
            if (translation.isEmpty()) return null
            val start = raw.indexOf(HEARD)
            val heard = if (start in 0 until out) raw.substring(start + HEARD.length, out).trim() else ""
            return Reply(heard, translation)
        }
    }
}
