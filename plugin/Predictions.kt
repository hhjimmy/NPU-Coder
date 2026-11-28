// SPDX-License-Identifier: AGPL-3.0-only
package npucoder

import com.intellij.codeInsight.inline.completion.InlineCompletion
import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.session.InlineCompletionSession
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.psi.PsiFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Service(Service.Level.PROJECT)
internal class Predictions(private val project: Project, private val scope: CoroutineScope) : Disposable {
    private val projectId = UUID.randomUUID().toString()
    private val contexts = ContextCache(project)
    @Volatile private var current: Active? = null
    private var semantic: Job? = null
    private val diagnostics = java.lang.Boolean.getBoolean("npucoder.test.diagnostics")
    private val semanticEnabled = java.lang.Boolean.getBoolean("npucoder.internal.semantic")
    private val log = Logger.getInstance(Predictions::class.java)

    internal class Active(
        val id: String, val editor: Editor, val requestId: Long, val input: EditorContext,
        offset: Int, stamp: Long
    ) {
        val state = PredictionText(offset, stamp)
        val changes = MutableStateFlow(0L)
        var job: Job? = null
        @Volatile var sourceChanged = false
        fun signal() { changes.value++ }
    }

    init {
        val app = ApplicationManager.getApplication()
        val factory = EditorFactory.getInstance()
        app.messageBus.connect(this).subscribe(AnActionListener.TOPIC, object : AnActionListener {
            override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
                val editor = event.getData(CommonDataKeys.EDITOR)?.takeIf { it.project === project } ?: return
                val actionId = ActionManager.getInstance().getId(action)
                if (actionId !in NATIVE_ACCEPT_ACTIONS ||
                    InlineCompletionSession.getOrNull(editor)?.provider !is Provider) return
                val active = reusable(editor)
                if (active == null || editorBusy(editor)) {
                    if (current?.editor === editor) invalidate()
                    else InlineCompletion.getHandlerOrNull(editor)?.cancel()
                }
            }
        })
        factory.eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun beforeDocumentChange(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                contexts.invalidate(file)
                val active = current ?: return
                if (!app.isDispatchThread) {
                    if (active.input.file == file || active.input.dependencies.any { it.file == file }) invalidateOnEdt(active)
                    return
                }
                val affected = if (active.editor.document === event.document) {
                    !active.state.matches(event.oldTimeStamp, event.offset, event.oldLength, event.newFragment.toString())
                } else active.input.dependencies.any { it.file == file }
                if (affected) invalidate()
                else if (active.editor.document === event.document) semantic?.cancel()
            }

            override fun documentChanged(event: DocumentEvent) {
                val active = current ?: return
                if (!app.isDispatchThread || active.editor.document !== event.document) return
                if (!active.state.consume(event.oldTimeStamp, event.document.modificationStamp, event.offset,
                        event.oldLength, event.newFragment.toString())) {
                    invalidate(hide = false)
                } else {
                    active.signal()
                    app.invokeLater {
                        if (reusable(active.editor) === active && !editorBusy(active.editor) &&
                            InlineCompletionSession.getOrNull(active.editor) == null) {
                            InlineCompletion.getHandlerOrNull(active.editor)
                                ?.invokeEvent(InlineCompletionEvent.SuggestionInserted(active.editor, Provider.ID))
                        }
                    }
                    if (diagnostics) log.info("NPU-Coder prediction reuse id=" + active.id + " chars=" + active.state.consumed)
                }
            }
        }, this)
        factory.eventMulticaster.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                val active = current?.takeIf { it.editor === event.editor } ?: return
                app.invokeLater {
                    if (current === active && !editorMatches(active)) invalidate()
                }
            }
            override fun caretAdded(event: CaretEvent) {
                if (current?.editor === event.editor) invalidate()
            }
        }, this)
        factory.eventMulticaster.addSelectionListener(object : SelectionListener {
            override fun selectionChanged(e: SelectionEvent) {
                if (current?.editor === e.editor && e.editor.selectionModel.hasSelection()) invalidate()
            }
        }, this)
        factory.addEditorFactoryListener(object : EditorFactoryListener {
            override fun editorReleased(event: EditorFactoryEvent) {
                if (current?.editor === event.editor) invalidate(hide = false)
            }
        }, this)
        project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun selectionChanged(event: FileEditorManagerEvent) {
                    if (event.newFile != current?.input?.file) invalidate()
                }
            })
        project.messageBus.connect(this).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
            override fun rootsChanged(event: ModuleRootEvent) {
                contexts.clear()
                current?.let(::invalidateOnEdt)
            }
        })
        app.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun before(events: List<VFileEvent>) {
                for (event in events) {
                    val file = event.file ?: continue
                    contexts.invalidate(file)
                    val active = current ?: continue
                    if (VfsUtilCore.isAncestor(file, active.input.file, false) ||
                        active.input.dependencies.any { VfsUtilCore.isAncestor(file, it.file, false) }) {
                        invalidateOnEdt(active)
                    }
                }
            }
        })
    }

    private fun editorMatches(active: Active): Boolean {
        val editor = active.editor
        return !editor.isDisposed && !project.isDisposed && editor.caretModel.caretCount == 1 &&
            !editor.selectionModel.hasSelection() && editor.caretModel.offset == active.state.offset &&
            editor.document.modificationStamp == active.state.stamp
    }

    private fun valid(active: Active): Boolean =
        current === active && !active.sourceChanged && active.state.valid && editorMatches(active) && active.input.file.isValid &&
            contexts.rootVersion() == active.input.rootVersion && active.input.dependencies.all { it.valid() }

    fun reusable(editor: Editor): Active? = current?.takeIf {
        it.editor === editor && valid(it) && (!it.state.finished || it.state.unit != null)
    }

    fun editorBusy(editor: Editor): Boolean = LookupManager.getActiveLookup(editor) != null ||
        TemplateManager.getInstance(project).getActiveTemplate(editor) != null

    private fun invalidateOnEdt(active: Active) {
        active.sourceChanged = true
        val app = ApplicationManager.getApplication()
        if (app.isDispatchThread) {
            if (current === active) invalidate()
        } else {
            app.invokeLater { if (current === active) invalidate() }
        }
    }

    private fun invalidate(hide: Boolean = true) {
        val gone = current
        current = null
        semantic?.cancel()
        if (gone == null) return
        gone.state.invalidate()
        gone.signal()
        gone.job?.cancel()
        if (hide && !gone.editor.isDisposed && InlineCompletionSession.getOrNull(gone.editor)?.provider is Provider)
            InlineCompletion.getHandlerOrNull(gone.editor)?.cancel()
    }

    suspend fun capture(file: PsiFile, editor: Editor, stamp: Long, offset: Int): EditorContext? =
        contexts.capture(file, editor.document, stamp, offset)

    fun start(editor: Editor, requestId: Long, input: EditorContext, offset: Int, stamp: Long): Active? {
        if (editor.isDisposed || editor.document.modificationStamp != stamp || editor.caretModel.offset != offset ||
            input.prefix.isBlank() || editorBusy(editor)) return null
        invalidate(hide = false)
        val active = Active(UUID.randomUUID().toString(), editor, requestId, input, offset, stamp)
        current = active
        if (!valid(active)) {
            invalidate(hide = false)
            return null
        }
        if (diagnostics) log.info("NPU-Coder prediction started id=" + active.id +
            " language=" + input.language + " facts=" + input.facts.size + " dependencies=" + input.dependencies.size)
        active.job = scope.launch(Dispatchers.EDT) {
            var completed = false
            try {
                completed = service<Backend>().generate(active.id, projectId, input.prefix, input.suffix,
                    input.language, enrichment(input), onTrim = { trimPreview(active, it) }) { delta ->
                    if (!valid(active)) {
                        if (current === active) invalidate()
                    } else {
                        active.state.append(delta)
                        active.signal()
                    }
                }
            } finally {
                if (current === active) {
                    if (!completed) {
                        val state = active.state
                        val safeEnd = maxOf(state.consumed, state.generated.lastIndexOf('\n') + 1)
                        if (safeEnd < state.generated.length) trimPreview(active, safeEnd)
                    }
                    active.state.finish()
                    active.signal()
                    if (diagnostics) log.info("NPU-Coder prediction finished id=" + active.id +
                        " complete=" + completed + " chars=" + active.state.generated.length)
                }
            }
            if (completed && valid(active) && active.state.consumed == 0) scheduleSemantic(input)
        }
        return active
    }

    private fun trimPreview(active: Active, length: Int) {
        if (current !== active) return
        if (!active.state.trim(length)) {
            invalidate()
            return
        }
        active.signal()
        val editor = active.editor
        val handler = InlineCompletion.getHandlerOrNull(editor)
        val session = InlineCompletionSession.getOrNull(editor)
        if (session?.provider is Provider) handler?.cancel()
        if ((session == null || session.provider is Provider) && reusable(editor) === active) {
            handler?.invokeEvent(InlineCompletionEvent.SuggestionInserted(editor, Provider.ID))
        }
    }

    fun acceptanceUnit(editor: Editor, rendered: String): String? {
        val active = reusable(editor) ?: return null
        val unit = active.state.unit ?: return null
        return unit.takeIf {
            !editorBusy(editor) && rendered.startsWith(unit) &&
                active.state.remaining.startsWith(rendered)
        }
    }

    fun canAccept(editor: Editor): Boolean {
        val session = InlineCompletionSession.getOrNull(editor) ?: return false
        return session.provider is Provider && session.context.startOffset() == editor.caretModel.offset &&
            acceptanceUnit(editor, session.context.textToInsert()) != null
    }

    data class Preview(val text: String, val end: Int, val finished: Boolean)

    suspend fun preview(active: Active, sent: Int): Preview? {
        while (true) {
            val (revision, update, terminal) = withContext(Dispatchers.EDT) {
                val state = active.state
                val eligible = valid(active) && !editorBusy(active.editor)
                val from = maxOf(sent, state.consumed)
                val text = if (eligible && from <= state.generated.length) state.generated.substring(from) else ""
                val done = !eligible || state.finished || from > state.generated.length
                Triple(active.changes.value,
                    Preview(text, from + text.length, done).takeIf { text.isNotEmpty() || done }, done)
            }
            if (update != null || terminal) return update
            active.changes.first { it != revision }
        }
    }

    private fun enrichment(input: EditorContext): String {
        val factual = input.enrichment()
        val source = input.semanticSource ?: return factual
        if (!semanticEnabled || input.language.lowercase() !in setOf("c", "c++", "objectivec", "java", "kotlin", "javascript", "typescript"))
            return factual
        val summary = contexts.semantic(source)?.text ?: return factual
        return (factual + "// Purpose: " + summary + "\n").takeIf { it.length <= 480 } ?: factual
    }

    private fun scheduleSemantic(input: EditorContext) {
        val source = input.semanticSource ?: return
        if (!semanticEnabled || contexts.contains(source)) return
        semantic?.cancel()
        semantic = scope.launch(Dispatchers.EDT) {
            delay(2200)
            if (!source.version.valid() || input.rootVersion != contexts.rootVersion()) return@launch
            val output = StringBuilder()
            service<Backend>().generate(UUID.randomUUID().toString(), projectId, source.code, "",
                input.language, "", semantic = true) { output.append(it) }
            val text = output.lineSequence().firstOrNull()?.trim().orEmpty()
            if (text.length in 10..144 && text.endsWith(".") && source.version.valid() &&
                input.rootVersion == contexts.rootVersion()) {
                contexts.publish(SemanticEntry(source, SemanticKind.INFERENCE, text))
            }
        }
    }

    private companion object {
        val NATIVE_ACCEPT_ACTIONS = setOf(
            "InsertInlineCompletionAction", "InsertInlineCompletionLineAction", "InsertInlineCompletionWordAction"
        )
    }

    override fun dispose() {
        current?.job?.cancel()
        semantic?.cancel()
        contexts.clear()
        val backend = ApplicationManager.getApplication().serviceIfCreated<Backend>()
        backend?.clearProject(projectId)
    }
}

