package app.coco.mail

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.core.ai.TranslationPrefs
import app.coco.core.auth.CocoAuth
import app.coco.core.calendar.Calendar
import app.coco.core.network.ApiException
import app.coco.core.settings.SettingsHere
import app.coco.core.settings.TranslationSettingsHere
import app.coco.core.settings.thatFit
import java.util.concurrent.TimeUnit

/** Mail's settings that are the person's, on all their phones. How a phone is notified is its own. */
class MailSettingsHere(private val settings: MailSettings, translation: TranslationPrefs) : SettingsHere {
  private val translation = TranslationSettingsHere(translation)

  override fun read(): Map<String, String> {
    val calendar = settings.calendar.value
    return (translation.read() + if (calendar == USUAL) emptyMap() else mapOf("calendar" to calendar.id)).thatFit()
  }

  override fun write(name: String, value: String?) {
    if (name == "calendar") settings.setCalendar(if (value == null) USUAL else Calendar.entries.firstOrNull { it.id == value } ?: return)
    else translation.write(name, value)
  }

  private companion object {
    val USUAL = Calendar.of(null)
  }
}

/** Tells the server what was set here and takes over what was set on other phones, as soon as there is a connection. */
class SettingsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!CocoAuth.account.isSignedIn) return Result.success()
    return try {
      Mail.saved.sync(Mail.api::saveSettings)
      Result.success()
    } catch (e: ApiException) {
      if (e.isTemporary) Result.retry() else Result.failure()
    }
  }

  companion object {
    fun start(context: Context) {
      if (!CocoAuth.account.isSignedIn) return
      val request = OneTimeWorkRequestBuilder<SettingsWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork("settings", ExistingWorkPolicy.REPLACE, request)
    }
  }
}
