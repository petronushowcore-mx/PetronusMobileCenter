package mcc.app.data

import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap

/**
 * one running action per button. A second tap on the same button while its action runs starts nothing and
 * returns the running job. Before, every tap started the Termux command again and queued one more line in the bottom
 * bar: ten fast taps = ten commands and ten lines, still arriving after the screen was left.
 *
 * The button is the op line key together with the action's progress text. Two different actions that share one op
 * line still both run, as before: two trash kinds, “Save retention” for two kinds, “Refresh” and “Done” of one
 * task. Only the same action is not started twice while it runs.
 */
class OneAtATime {
    private val jobs = ConcurrentHashMap<String, Job>()

    /** the job of the action [running] on the op line [key] while it still runs; else the job [start] launches,
     *  remembered until it completes. [start] runs only when nothing of this action is running. */
    @Synchronized
    fun launch(key: String, running: String, start: () -> Job): Job {
        val id = key + '\u0000' + running
        jobs[id]?.takeIf { it.isActive }?.let { return it }
        val job = start()
        jobs[id] = job
        job.invokeOnCompletion { jobs.remove(id, job) }
        return job
    }
}
