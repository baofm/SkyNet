package com.skynet.capture.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
    val combinedOutput: String
        get() = listOf(stdout.trim(), stderr.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}

object RootManager {

    suspend fun isRootAvailable(): Boolean {
        val result = exec("id", timeoutMs = 5_000L)
        return result.isSuccess && result.stdout.contains("uid=0")
    }

    suspend fun exec(
        command: String,
        timeoutMs: Long = 15_000L,
        globalMountNamespace: Boolean = false
    ): ShellResult =
        withContext(Dispatchers.IO) {
            var process: Process? = null
            try {
                val cmd = if (globalMountNamespace) {
                    listOf("su", "-mm", "-c", command)
                } else {
                    listOf("su", "-c", command)
                }
                process = ProcessBuilder(cmd).start()

                val stdoutBuilder = StringBuilder()
                val stderrBuilder = StringBuilder()

                val outThread = Thread {
                    try {
                        BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                            var line: String?
                            while (reader.readLine().also { line = it } != null) {
                                stdoutBuilder.appendLine(line)
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
                val errThread = Thread {
                    try {
                        BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                            var line: String?
                            while (reader.readLine().also { line = it } != null) {
                                stderrBuilder.appendLine(line)
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
                outThread.start()
                errThread.start()

                val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    outThread.join(500)
                    errThread.join(500)
                    return@withContext ShellResult(
                        exitCode = -1,
                        stdout = stdoutBuilder.toString().trim(),
                        stderr = "Command timed out after ${timeoutMs}ms"
                    )
                }

                outThread.join(1_000)
                errThread.join(1_000)

                ShellResult(
                    exitCode = process.exitValue(),
                    stdout = stdoutBuilder.toString().trim(),
                    stderr = stderrBuilder.toString().trim()
                )
            } catch (e: Exception) {
                process?.destroyForcibly()
                ShellResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = e.message ?: e.javaClass.simpleName
                )
            }
        }
}
