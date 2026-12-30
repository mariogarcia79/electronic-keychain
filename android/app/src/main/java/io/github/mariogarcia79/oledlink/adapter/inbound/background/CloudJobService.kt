package io.github.mariogarcia79.oledlink.adapter.inbound.background

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import io.github.mariogarcia79.oledlink.OledLinkApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Periodic poll of the server (no push notifications): new gifts, answers and updates.
 * Android runs it every 15 minutes at most, and only with network.
 */
class CloudJobService : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val c = (application as OledLinkApp).container
        job = c.scope.launch {
            try {
                withContext(Dispatchers.IO) { c.cloud.refresh() }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }

    companion object {
        private const val ID = 4207

        /** The cloud is optional: if Android does not allow scheduling the job, the app carries on without it. */
        fun schedule(context: Context) = try {
            scheduleOrThrow(context)
        } catch (e: Exception) {
            android.util.Log.w("Ojos", "Cannot schedule the periodic poll", e)
        }

        private fun scheduleOrThrow(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (js.allPendingJobs.any { it.id == ID }) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(context, CloudJobService::class.java))
                    .setPeriodic(15 * 60_000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}
