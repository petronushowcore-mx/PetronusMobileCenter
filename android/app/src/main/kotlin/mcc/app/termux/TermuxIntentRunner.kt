package mcc.app.termux

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import mcc.core.termux.RunOutcome
import mcc.core.termux.TermuxCommand
import mcc.core.termux.TermuxPaths
import mcc.core.termux.TermuxResult
import mcc.core.termux.TermuxSetup
import mcc.core.termux.TermuxRunner
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Termux official RUN_COMMAND intent (https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent).
 * Background command, argv only (no shell), result back through an explicit mutable PendingIntent
 * to our non-exported [TermuxResultReceiver].
 */
class TermuxIntentRunner(private val ctx: Context) : TermuxRunner {

    fun termuxInstalled(): Boolean = try {
        ctx.packageManager.getPackageInfo(TermuxPaths.PACKAGE, 0); true
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun permissionGranted(): Boolean =
        ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    override suspend fun run(command: TermuxCommand): RunOutcome {
        if (!termuxInstalled()) return RunOutcome.NotDelivered("Install Termux from F-Droid or GitHub", TermuxSetup.State.NOT_INSTALLED)
        if (!permissionGranted()) return RunOutcome.NotDelivered("Missing Run commands in Termux environment permission", TermuxSetup.State.NO_PERMISSION)
        val id = seq.incrementAndGet()
        val d = CompletableDeferred<TermuxResult>()
        pending[id] = d
        val intent = buildIntent(command, id)
        try {
            try {
                ctx.startService(intent)
            } catch (_: IllegalStateException) {
                ctx.startForegroundService(intent)        // app in background (e.g. result after the widget)
            }
        } catch (e: SecurityException) {
            pending.remove(id)
            return RunOutcome.NotDelivered("Termux refused (${e.message ?: "SecurityException"}). Grant Run commands in Termux environment permission", TermuxSetup.State.NO_PERMISSION)
        } catch (e: Exception) {
            pending.remove(id)
            return RunOutcome.NotDelivered("${e.javaClass.simpleName}: ${e.message}")
        }
        val r = withTimeoutOrNull(command.timeoutMs) { d.await() }
        pending.remove(id)
        return if (r != null) RunOutcome.Completed(r) else RunOutcome.TimedOut
    }

    private fun buildIntent(c: TermuxCommand, id: Int): Intent {
        val back = Intent(ctx, TermuxResultReceiver::class.java)
            .putExtra(EXTRA_EXEC_ID, id)
            .putExtra(EXTRA_KIND, c.kind)
        val flags = PendingIntent.FLAG_ONE_SHOT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)   // Termux adds the result extras
        val pi = PendingIntent.getBroadcast(ctx, id, back, flags)
        return Intent(ACTION).apply {
            component = ComponentName(TermuxPaths.PACKAGE, SERVICE)
            putExtra("com.termux.RUN_COMMAND_PATH", c.path)
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", c.args.toTypedArray())
            putExtra("com.termux.RUN_COMMAND_WORKDIR", c.workdir)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", c.label)
            putExtra("com.termux.RUN_COMMAND_COMMAND_DESCRIPTION", ctx.getString(mcc.app.R.string.app_name) + " " + mcc.app.BuildConfig.VERSION_NAME)
            c.stdin?.let { putExtra("com.termux.RUN_COMMAND_STDIN", it) }
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
        }
    }

    companion object {
        const val PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val ACTION = "com.termux.RUN_COMMAND"
        const val SERVICE = "com.termux.app.RunCommandService"
        const val EXTRA_EXEC_ID = "mcc.exec_id"
        const val EXTRA_KIND = "mcc.kind"

        private val pending = ConcurrentHashMap<Int, CompletableDeferred<TermuxResult>>()
        private val seq = AtomicInteger(((System.currentTimeMillis() / 1000) % 100_000).toInt() * 100)

        /** true if a live coroutine was waiting for this result */
        fun complete(id: Int, r: TermuxResult): Boolean = pending.remove(id)?.complete(r) ?: false

        fun parseBundle(b: Bundle?): TermuxResult {
            if (b == null) return TermuxResult("", "", null, err = 1, errmsg = "Termux reply missing result")
            fun num(k: String): Int? = when (val v = b.get(k)) {
                is Int -> v; is Long -> v.toInt(); is String -> v.toIntOrNull(); else -> null
            }
            return TermuxResult(
                stdout = b.getString("stdout") ?: "",
                stderr = b.getString("stderr") ?: "",
                exitCode = num("exitCode"),
                err = num("err") ?: -1,
                errmsg = b.getString("errmsg"),
                stdoutOriginalLength = num("stdout_original_length"),
            )
        }
    }
}
