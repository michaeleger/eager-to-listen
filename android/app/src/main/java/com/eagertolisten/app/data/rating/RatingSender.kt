package com.eagertolisten.app.data.rating

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.repository.PodcastRepository
import com.eagertolisten.app.settings.PlayerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends ratings to the suggestion feed an episode came from. WorkManager holds each one until the
 * phone is online, so a tap in a parking garage still counts.
 */
object RatingSender {
    private const val PREFS_NAME = "eager_ratings"
    private const val PREF_SERVICES = "services"
    private const val RATING_PREFIX = "rating_"

    /** The listener tapped a rating. A change of mind replaces one that hasn't been sent yet. */
    fun rate(context: Context, link: RatingLink, rating: Rating) {
        val prefs = prefs(context)
        val services = prefs.getStringSet(PREF_SERVICES, emptySet()).orEmpty()
        prefs.edit()
            .putString(RATING_PREFIX + link.key, rating.code)
            .putStringSet(PREF_SERVICES, services + link.service)
            .apply()
        send(context, "rating-${link.key}", link.urlFor(rating))
    }

    fun savedRating(context: Context, link: RatingLink): Rating? =
        Rating.fromCode(prefs(context).getString(RATING_PREFIX + link.key, null))

    /** Whether the listener has ever rated an episode of a suggestion feed. */
    fun hasRatedAny(context: Context): Boolean = !prefs(context).getStringSet(PREF_SERVICES, emptySet()).isNullOrEmpty()

    /**
     * The episode ended ([positionSeconds] null) or was left at [positionSeconds]. Does nothing unless
     * the listener turned this on, and even then only for a service they have rated by hand: otherwise
     * any podcast could put a rating link in its notes and collect listening data.
     */
    fun reportProgress(context: Context, episode: Episode?, positionSeconds: Long?) {
        if (episode == null || !PlayerSettings.current().shareSuggestionProgress) return
        val link = RatingLink.find(episode.description) ?: return
        if (link.service !in prefs(context).getStringSet(PREF_SERVICES, emptySet()).orEmpty()) return
        val url = when {
            positionSeconds == null -> link.finishedUrl()
            episode.durationSeconds > 0 -> link.leftUrl(positionSeconds.toDouble() / episode.durationSeconds)
            else -> return
        }
        send(context, "progress-${link.key}", url)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun send(context: Context, name: String, url: String) {
        val work = OneTimeWorkRequestBuilder<RatingWorker>()
            .setInputData(workDataOf(RatingWorker.KEY_URL to url))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, work)
    }
}

class RatingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
        try {
            PodcastRepository.getOkHttpClient().newCall(Request.Builder().url(url).build()).execute().use { response ->
                outcome(response.code, response.body?.string().orEmpty(), runAttemptCount)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Rating not sent yet: ${e.javaClass.simpleName}") // never log the address
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val KEY_URL = "url"
        private const val TAG = "RatingWorker"
        private const val MAX_ATTEMPTS = 8

        /** Google answers script errors with a 200 web page, so only the JSON reply proves delivery. */
        fun outcome(code: Int, body: String, attempt: Int): Result {
            val reply = if (code == 200) runCatching { JSONObject(body) }.getOrNull() else null
            return when {
                reply?.optBoolean("ok") == true -> Result.success()
                reply != null -> Result.failure() // understood and refused: trying again won't help
                attempt < MAX_ATTEMPTS -> Result.retry()
                else -> Result.failure()
            }
        }
    }
}
