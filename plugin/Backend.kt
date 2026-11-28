// SPDX-License-Identifier: AGPL-3.0-only
package npucoder

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.components.Service
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.BufferedWriter
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

@Service
class Backend : Disposable {
    private val gson = Gson()
    private val lock = Any()
    private val log = Logger.getInstance(Backend::class.java)
    private val diagnostic = java.lang.Boolean.getBoolean("npucoder.test.diagnostics")
    private var worker: Worker? = null
    private var active: Reply? = null
    private var latestCompletion = 0L
    private var attempts = 0
    private var disabled = false
    private var notified = false

    private class Worker(val process: Process, val input: BufferedWriter) {
        val ready = CompletableDeferred<Boolean>()
    }
    private sealed interface Update {
        data class Delta(val text: String) : Update
        data class Trim(val length: Int) : Update
    }
    private class Reply(val id: String) {
        val channel = Channel<Update>(Channel.UNLIMITED)
        @Volatile var transportFailed = false
        @Volatile var completed = false
    }
    fun warm() { runCatching { synchronized(lock) { workerLocked() } }.onFailure { failStartup() } }

    private fun notice() {
        if (notified) return
        notified = true
        NotificationGroupManager.getInstance().getNotificationGroup("NPU-Coder")
            .createNotification("NPU-Coder",
                "The Intel NPU service is unavailable. Check the Intel NPU driver and plugin installation.",
                NotificationType.WARNING).notify(null)
    }

    private fun failStartup() = synchronized(lock) { if (!disabled) notice() }

    private fun workerLocked(): Worker? {
        if (disabled || attempts >= 2 && worker?.process?.isAlive != true) return null
        worker?.takeIf { it.process.isAlive }?.let { return it }
        attempts++
        val home = PluginManagerCore.getPlugin(PluginId.getId("local.npucoder"))!!.pluginPath.resolve("payload")
        val cache = Path.of(PathManager.getSystemPath(), "npucoder", "qwen05-g128-ov2026.4.1")
        Files.createDirectories(cache)
        val builder = ProcessBuilder(home.resolve("python/python.exe").toString(), "-I", "-B", "-u",
            home.resolve("backend/worker.py").toString(), home.resolve("model").toString(), cache.toString())
            .directory(home.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
        builder.environment().keys.removeIf { key ->
            val upper = key.uppercase(java.util.Locale.ROOT)
            upper.startsWith("PYTHON") || upper.startsWith("OPENVINO") || upper.startsWith("NPUW") ||
                upper == "DISABLE_OPENVINO_GENAI_NPU_L0" || upper == "NPUCODER_FIXTURE_TRACE"
        }
        if (diagnostic) {
            builder.environment()["OPENVINO_LOG_LEVEL"] = "3"
            log.info("NPU-Coder starting worker attempt=" + attempts)
        }
        val process = builder.start()
        val result = Worker(process, process.outputStream.bufferedWriter(Charsets.UTF_8))
        worker = result
        thread(isDaemon = true, name = "NPU-Coder pipe") { receive(result) }
        return result
    }

    private fun receive(source: Worker) {
        try {
            source.process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (!line.startsWith("NPUCODER/1 ")) {
                        if (diagnostic && ("EXECUTION_DEVICES" in line || line.trim().startsWith("NPU:")))
                            log.info("NPU-Coder runtime " + line.trim())
                        continue
                    }
                    val message = gson.fromJson(line.removePrefix("NPUCODER/1 "), JsonObject::class.java)
                    synchronized(lock) {
                        if (worker !== source || disabled) return
                        val kind = message.get("kind").asString
                        when (kind) {
                            "ready" -> {
                                source.ready.complete(true)
                                if (diagnostic) log.info("NPU-Coder ready pid=" + source.process.pid() + " ms=" + message.get("ms"))
                            }
                            "unavailable" -> {
                                if (diagnostic) log.info("NPU-Coder worker unavailable")
                                attempts = 2
                                source.ready.complete(false)
                                notice()
                            }
                            else -> {
                                val reply = active?.takeIf { it.id == message.get("id").asString }
                                if (reply != null) {
                                    if (kind == "delta") reply.channel.trySend(Update.Delta(message.get("text").asString))
                                    else if (kind == "trim") reply.channel.trySend(Update.Trim(message.get("length").asInt))
                                    else {
                                        if (diagnostic && kind == "done") log.info("NPU-Coder metrics " + message.get("metrics"))
                                        reply.completed = kind == "done" && !message.get("cancelled").asBoolean
                                        if (kind == "error") reply.transportFailed = true
                                        reply.channel.close()
                                        active = null
                                        if (kind == "error") {
                                            if (attempts >= 2) notice()
                                            source.process.destroy()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (failure: Exception) {
            if (diagnostic) log.info("NPU-Coder worker reader " + failure.javaClass.simpleName)
            source.process.destroy()
        } finally {
            if (diagnostic) log.info("NPU-Coder worker ended pid=" + source.process.pid())
            synchronized(lock) {
                source.ready.complete(false)
                retireLocked(source)
            }
        }
    }

    private fun retireLocked(source: Worker) {
        if (worker !== source) return
        worker = null
        active?.transportFailed = true
        active?.channel?.close()
        active = null
        if (!disabled && attempts >= 2) notice()
    }

    private fun write(source: Worker, message: Map<String, String>) {
        source.input.write(gson.toJson(message))
        source.input.newLine()
        source.input.flush()
    }

    fun clearProject(project: String) {
        synchronized(lock) {
            worker?.let { runCatching { write(it, mapOf("op" to "clear", "id" to project)) } }
        }
    }

    private enum class Outcome { COMPLETE, RETRY, INCOMPLETE }

    suspend fun generate(
        id: String, project: String, prefix: String, suffix: String,
        language: String, context: String, semantic: Boolean = false,
        onTrim: suspend (Int) -> Unit = {}, emit: suspend (String) -> Unit
    ): Boolean {
        val generation = synchronized(lock) {
            if (!semantic) latestCompletion++
            latestCompletion
        }
        val message = mapOf("op" to if (semantic) "semantic" else "complete",
            "id" to id, "project" to project, "prefix" to prefix, "suffix" to suffix,
            "language" to language, "context" to context)
        val outcome = generateOnce(id, generation, semantic, message, onTrim, emit)
        if (outcome == Outcome.RETRY && !semantic) {
            if (diagnostic) log.info("NPU-Coder retrying interrupted request id=" + id)
            return generateOnce(id, generation, semantic, message, onTrim, emit) == Outcome.COMPLETE
        }
        return outcome == Outcome.COMPLETE
    }

    private suspend fun generateOnce(
        id: String, generation: Long, semantic: Boolean, message: Map<String, String>,
        onTrim: suspend (Int) -> Unit, emit: suspend (String) -> Unit
    ): Outcome {
        val reply = Reply(id)
        var source: Worker? = null
        var delivered = false
        val submitted = try {
            withContext(Dispatchers.IO) {
                val launched = synchronized(lock) {
                    if (disabled || generation != latestCompletion || semantic && active != null) null
                    else workerLocked()
                } ?: return@withContext false
                source = launched
                if (withTimeoutOrNull(60_000) { launched.ready.await() } != true) {
                    reply.transportFailed = synchronized(lock) { attempts < 2 && worker !== launched }
                    return@withContext false
                }
                synchronized(lock) {
                    if (disabled || generation != latestCompletion || semantic && active != null) return@synchronized false
                    if (worker !== launched || !launched.process.isAlive) {
                        reply.transportFailed = true
                        return@synchronized false
                    }
                    active?.channel?.close()
                    active = reply
                    write(launched, message)
                    true
                }
            }
        } catch (failure: IOException) {
            if (diagnostic) log.info("NPU-Coder worker IPC " + failure.javaClass.simpleName)
            reply.transportFailed = true
            source?.let {
                synchronized(lock) { retireLocked(it) }
                it.process.destroy()
            }
            if (source == null) failStartup()
            false
        } catch (cancelled: CancellationException) {
            release(reply, source)
            throw cancelled
        }
        try {
            if (submitted) withTimeoutOrNull(20_000) {
                for (update in reply.channel) {
                    delivered = true
                    when (update) {
                        is Update.Delta -> emit(update.text)
                        is Update.Trim -> onTrim(update.length)
                    }
                }
            }
            return when {
                reply.completed -> Outcome.COMPLETE
                !delivered && reply.transportFailed -> Outcome.RETRY
                else -> Outcome.INCOMPLETE
            }
        } finally {
            release(reply, source)
        }
    }

    private suspend fun release(reply: Reply, source: Worker?) {
        reply.channel.cancel()
        withContext(Dispatchers.IO + NonCancellable) {
            synchronized(lock) {
                if (active === reply) {
                    active = null
                    source?.let { runCatching { write(it, mapOf("op" to "cancel", "id" to reply.id)) } }
                }
            }
        }
    }

    override fun dispose() {
        synchronized(lock) {
            disabled = true
            active?.channel?.close()
            worker?.process?.destroy()
        }
    }
}
