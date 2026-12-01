package dev.rootwatch.app.data

import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ShellOutput(
    val out: List<String>,
    val err: List<String>,
    val ok: Boolean,
    val code: Int,
) {
    fun errorText(): String = err.joinToString("\n").trim().ifEmpty { "exit code $code" }
}

/** Thin wrapper over libsu. Commands only run when called, nothing stays resident. */
object RootShell {

    suspend fun hasRoot(): Boolean = withContext(Dispatchers.IO) {
        var shell = Shell.getShell()
        if (!shell.isRoot) {
            // root may have been granted since the last attempt, so drop the cached non-root shell and retry
            runCatching { shell.close() }
            shell = Shell.getShell()
        }
        shell.isRoot
    }

    suspend fun run(command: String): ShellOutput = withContext(Dispatchers.IO) {
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        val result = Shell.cmd(command).to(out, err).exec()
        ShellOutput(out, err, result.isSuccess, result.code)
    }
}
