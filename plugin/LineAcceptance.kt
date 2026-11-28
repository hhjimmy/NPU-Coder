// SPDX-License-Identifier: AGPL-3.0-only
package npucoder

import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.session.InlineCompletionSession
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestionUpdateManager
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionVariant
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.editor.actionSystem.EditorActionHandler

/** Never shadow the configured shortcut while a preview is still incomplete. */
open class AcceptReadyLine(private val original: EditorActionHandler) : EditorActionHandler() {
    override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext): Boolean {
        if (!ownsSession(editor)) return original.isEnabled(editor, caret, dataContext)
        return editor.project?.service<Predictions>()?.canAccept(editor) == true &&
            original.isEnabled(editor, caret, dataContext)
    }

    override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext) {
        if (!ownsSession(editor)) {
            original.execute(editor, caret, dataContext)
            return
        }
        if (editor.project?.service<Predictions>()?.canAccept(editor) != true) return
        accept(editor, caret, dataContext)
    }

    protected open fun accept(editor: Editor, caret: Caret?, dataContext: DataContext) {
        original.execute(editor, caret, dataContext)
    }

    override fun executeInCommand(editor: Editor, dataContext: DataContext) =
        original.executeInCommand(editor, dataContext)

    override fun getCommandGroupId(editor: Editor) = original.getCommandGroupId(editor)

    private fun ownsSession(editor: Editor) =
        InlineCompletionSession.getOrNull(editor)?.provider is Provider
}

/** Redirect the configured full-accept action only for our session. */
class AcceptOneLine(original: EditorActionHandler) : AcceptReadyLine(original) {
    override fun accept(editor: Editor, caret: Caret?, dataContext: DataContext) {
        val line = ActionManager.getInstance().getAction("InsertInlineCompletionLineAction") as EditorAction
        line.handler.execute(editor, caret, dataContext)
    }
}

/**
 * Use the native partial-accept event and variant update. The stock line policy can
 * also insert a matching brace or quote from a later line, so use our exact cut.
 */
internal object LineUpdates : InlineCompletionSuggestionUpdateManager.Default() {
    override fun onInsertNextLine(
        event: InlineCompletionEvent.InsertNextLine,
        variant: InlineCompletionVariant.Snapshot
    ): InlineCompletionSuggestionUpdateManager.UpdateResult {
        val editor = event.editor
        val predictions = editor.project?.service<Predictions>()
            ?: return InlineCompletionSuggestionUpdateManager.UpdateResult.Invalidated
        val text = variant.elements.joinToString("") { it.text }
        val unit = predictions.acceptanceUnit(editor, text)
            ?: return InlineCompletionSuggestionUpdateManager.UpdateResult.Same
        return ignoreDocumentAndCaretChanges(editor) {
            val offset = editor.caretModel.offset
            editor.document.insertString(offset, unit)
            editor.caretModel.moveToOffset(offset + unit.length)
            val remaining = text.drop(unit.length)
            val elements = if (remaining.isEmpty()) emptyList() else
                listOf(InlineCompletionGrayTextElement(remaining))
            InlineCompletionSuggestionUpdateManager.UpdateResult.Changed(variant.copy(elements))
        }
    }
}

