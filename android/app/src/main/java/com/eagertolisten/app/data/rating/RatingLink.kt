package com.eagertolisten.app.data.rating

/** What a listener can say about a suggested episode. [code] is what the suggestion feed expects. */
enum class Rating(val code: String) {
    LIKE("like"),
    DISLIKE("dislike"),
    WRONG_TOPIC("not_topic"),
    WRONG_SHOW("not_show"),
    WRONG_LENGTH("too_long");

    val isDislike: Boolean get() = this != LIKE

    companion object {
        fun fromCode(code: String?): Rating? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The rating address a suggestion feed (see /discover) puts in an episode's show notes: a link whose
 * href ends in `#etl-rate`. It carries a code for that one episode, so there is nothing to set up.
 */
data class RatingLink(private val urlWithoutSignal: String) {
    /** Which service this belongs to. Automatic progress only goes to services already rated by hand. */
    val service: String get() = urlWithoutSignal.substringBefore('?')

    /** Stable per episode, without storing the address itself as a key. */
    val key: String get() = Integer.toHexString(urlWithoutSignal.hashCode())

    fun urlFor(rating: Rating): String = "$urlWithoutSignal&s=${rating.code}&o=json"

    fun finishedUrl(): String = "$urlWithoutSignal&s=finished&f=1&o=json"

    /** [fraction] is how much was played, 0 to 1. */
    fun leftUrl(fraction: Double): String {
        val hundredths = (fraction.coerceIn(0.0, 1.0) * 100).toInt()
        return "$urlWithoutSignal&s=left&f=${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}&o=json"
    }

    companion object {
        private val HREF = Regex("href\\s*=\\s*[\"'](https://[^\"'\\s#]+)#etl-rate[\"']", RegexOption.IGNORE_CASE)

        /** Finds the rating link in raw show notes, or null for every ordinary episode. */
        fun find(description: String?): RatingLink? {
            if (description == null || !description.contains("#etl-rate")) return null
            val url = HREF.find(description)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return null
            val query = url.substringAfter('?', "").split('&').filter { it.isNotEmpty() && !it.startsWith("s=") }
            return if (query.isEmpty()) null else RatingLink(url.substringBefore('?') + "?" + query.joinToString("&"))
        }
    }
}
