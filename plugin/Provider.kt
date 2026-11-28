// SPDX-License-Identifier: AGPL-3.0-only
package npucoder

import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.InlineCompletionProvider
import com.intellij.codeInsight.inline.completion.InlineCompletionProviderID
import com.intellij.codeInsight.inline.completion.InlineCompletionRequest
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSingleSuggestion
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestionUpdateManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.SystemInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private fun supportedHost() = SystemInfo.isWindows && System.getProperty("os.arch") == "amd64"

class Warmup : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (supportedHost()) withContext(Dispatchers.IO) { service<Backend>().warm() }
    }
}

class Provider : InlineCompletionProvider {
    companion object {
        internal val ID = InlineCompletionProviderID("npu-coder")
    }
    override val id = ID
    override val suggestionUpdateManager: InlineCompletionSuggestionUpdateManager get() = LineUpdates

    override fun isEnabled(event: InlineCompletionEvent): Boolean {
        if (!supportedHost()) return false
        val editor = when (event) {
            is InlineCompletionEvent.DocumentChange -> event.editor
            is InlineCompletionEvent.SuggestionInserted -> event.editor
            else -> return false
        }
        val project = editor.project ?: return false
        if (editor.isDisposed || editor.isViewer || editor.caretModel.caretCount != 1 ||
            editor.selectionModel.hasSelection()) return false
        val predictions = project.service<Predictions>()
        return !predictions.editorBusy(editor) && (event is InlineCompletionEvent.DocumentChange ||
            predictions.reusable(editor) != null)
    }

    override fun restartOn(event: InlineCompletionEvent) = event is InlineCompletionEvent.DocumentChange

    override suspend fun getSuggestion(request: InlineCompletionRequest) = InlineCompletionSingleSuggestion.build {
        val editor = request.editor
        val project = editor.project ?: return@build
        if (request.file.language.id == "TEXT" || request.file.virtualFile == null) return@build
        val predictions = project.service<Predictions>()
        val started = System.nanoTime()
        val offset = request.endOffset
        val stamp = request.document.modificationStamp
        val cached = withContext(Dispatchers.EDT) { predictions.reusable(editor) }
        val active = cached ?: run {
            if (request.event is InlineCompletionEvent.SuggestionInserted) return@build
            delay(140)
            val input = predictions.capture(request.file, editor, stamp, offset) ?: return@build
            withContext(Dispatchers.EDT) { predictions.start(editor, request.requestId, input, offset, stamp) }
                ?: return@build
        }
        var sent = withContext(Dispatchers.EDT) { active.state.consumed }
        var first = true
        while (true) {
            val update = predictions.preview(active, sent) ?: break
            if (update.text.isNotEmpty()) {
                emit(InlineCompletionGrayTextElement(update.text))
                if (first && java.lang.Boolean.getBoolean("npucoder.test.diagnostics")) {
                    Logger.getInstance(Provider::class.java).info("NPU-Coder first editor element ms=" +
                        (System.nanoTime()-started)/1e6 + " reuse=" + (cached != null))
                }
                first = false
            }
            sent = update.end
            if (update.finished) break
        }
    }
}
