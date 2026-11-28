// SPDX-License-Identifier: AGPL-3.0-only
package alpha.test

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.inline.completion.session.InlineCompletionSession
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PluginInstaller
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.actionSystem.EditorActionManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.keymap.KeymapManager
import javax.swing.KeyStroke
import npucoder.ContextCache
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiDocumentManager
import kotlinx.coroutines.*
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

class Smoke : ProjectActivity {
    override suspend fun execute(project: Project) {
        val zip = System.getProperty("npucoder.test.zip") ?: return
        val base = project.basePath ?: return
        val log = Logger.getInstance(Smoke::class.java)
        try {
            log.info("ALPHA test project activity")
            delay(4500)
            val pluginId = PluginId.getId("local.npucoder")
            if (PluginManagerCore.getPlugin(pluginId)?.version != Path.of(zip).fileName.toString().removePrefix("NPU-Coder-").removeSuffix(".zip")) {
                val archive = Path.of(zip)
                val descriptor = withContext(Dispatchers.IO) {
                    Class.forName("com.intellij.ide.plugins.PluginDescriptorLoader")
                        .getMethod("loadDescriptorFromArtifact", Path::class.java, com.intellij.openapi.util.BuildNumber::class.java)
                        .invoke(null, archive, ApplicationInfo.getInstance().build) as? IdeaPluginDescriptorImpl
                } ?: error("ZIP descriptor could not be loaded")
                withContext(Dispatchers.IO) {
                    PluginInstaller.installAfterRestart(descriptor, archive, Path.of(PathManager.getPluginsPath()), false)
                }
                log.info("ALPHA ZIP pending restart id=" + descriptor.pluginId)
                return
            }
            log.info("PHASE2 default Tab actions=" + KeymapManager.getInstance().activeKeymap.getActionIds(KeyStroke.getKeyStroke("TAB")).joinToString())
            log.info("ALPHA installed " + PluginManagerCore.getPlugin(pluginId)?.version)
            withContext(Dispatchers.EDT) {
                val file = LocalFileSystem.getInstance().refreshAndFindFileByPath("$base/smoke.cpp") ?: error("Fixture missing")
                val editor = FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file), true)
                    ?: error("Editor unavailable")
                val document = editor.document
                val caret = editor.caretModel.primaryCaret
                val context = SimpleDataContext.builder().add(CommonDataKeys.EDITOR, editor)
                    .add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.VIRTUAL_FILE, file)
                    .add(CommonDataKeys.PSI_FILE, PsiManager.getInstance(project).findFile(file)).build()
                val typed = EditorActionManager.getInstance().typedAction
                fun action(id: String) {
                    val action = ActionManager.getInstance().getAction(id) ?: error("Missing action $id")
                    val event = AnActionEvent.createFromDataContext("AlphaTest", action.templatePresentation.clone(), context)
                    ActionUtil.performActionDumbAwareWithCallbacks(action, event)
                }
                fun prepare(prefix: String, suffix: String) {
                    WriteCommandAction.runWriteCommandAction(project, Runnable { document.setText(prefix + suffix) })
                    caret.moveToOffset(prefix.length)
                    LookupManager.hideActiveLookup(project)
                }
                fun inlays() = editor.inlayModel.getInlineElementsInRange(0,document.textLength).size +
                    editor.inlayModel.getAfterLineEndElementsInRange(0,document.textLength).size +
                    editor.inlayModel.getBlockElementsInRange(0,document.textLength).size
                fun capture(name: String) {
                    val panel = editor.component
                    if (panel.width <= 0 || panel.height <= 0) return
                    val image = BufferedImage(panel.width,panel.height,BufferedImage.TYPE_INT_RGB)
                    val graphics = image.createGraphics()
                    try { panel.printAll(graphics) } finally { graphics.dispose() }
                    ImageIO.write(image,"png",Path.of(PathManager.getLogPath(),"$name.png").toFile())
                }
                suspend fun waitForInlay(baseline: Int) {
                    withTimeout(70_000) { while (inlays() <= baseline) delay(40) }
                }
                val stop = "; }\n"
                val prefix = "// This function returns exactly the decimal integer 42.\nint answer() { return"
                prepare(prefix, stop)
                val baseline = inlays()
                typed.actionPerformed(editor, ' ', context)
                waitForInlay(baseline)
                check(document.text == prefix + " " + stop)
                capture("alpha-gray")
                delay(1600)
                action("InsertInlineCompletionAction")
                delay(250)
                val inserted = document.text.removePrefix(prefix + " ").removeSuffix(stop)
                log.info("ALPHA single=" + (document.text == prefix + " 42" + stop) + " chars=" + inserted.length +
                    " suffix=" + document.text.endsWith(stop))
                check(document.text.startsWith(prefix + " ") && document.text.endsWith(stop) && inserted.isNotBlank())
                capture("alpha-accepted")
                action(com.intellij.openapi.actionSystem.IdeActions.ACTION_UNDO)
                delay(250)
                check(document.text == prefix + " " + stop)
                action(com.intellij.openapi.actionSystem.IdeActions.ACTION_REDO)
                check(document.text == prefix + " 42" + stop)
                log.info("PHASE2 undo and redo PASS")

                val multi = "void swap_int(int& a, int& b) {\n   "
                val tail = "\n}"
                val expected = "int temp = a;\n    a = b;\n    b = temp;"
                val acceptId = "InsertInlineCompletionAction"
                val accept = ActionManager.getInstance().getAction(acceptId) as EditorAction
                fun enabled() = accept.handler.isEnabled(editor, caret, context)
                fun preview() = InlineCompletionSession.getOrNull(editor)?.context?.textToInsert().orEmpty()
                fun blockInlays() = editor.inlayModel.getBlockElementsInRange(0, document.textLength).size
                val started = System.nanoTime()
                fun elapsed() = (System.nanoTime() - started) / 1e6
                suspend fun predictionText(target: String) {
                    withTimeout(15_000) { while (preview().trimEnd() != target) delay(10) }
                }
                fun predictionIds() = java.nio.file.Files.readAllLines(Path.of(PathManager.getLogPath(),"idea.log"))
                    .filter { "NPU-Coder prediction started id=" in it }.map { it.substringAfter("id=").substringBefore(' ') }

                prepare(multi, tail)
                val beforeRequests = withContext(Dispatchers.IO) { predictionIds().size }
                val baseMulti = inlays()
                val baseBlocks = blockInlays()
                typed.actionPerformed(editor,' ',context)
                waitForInlay(baseMulti)
                check(preview().isNotBlank() && !preview().contains('\n') && !enabled())
                log.info("PHASE21 early native preview ms=" + elapsed() + " text=" + preview())
                val docBefore = multi + " " + tail
                check(document.text == docBefore)
                withTimeout(12_000) { while (!enabled()) delay(10) }
                log.info("PHASE21 first line ready ms=" + elapsed())
                predictionText(expected)
                val completedId = withContext(Dispatchers.IO) { predictionIds().last() }
                withTimeout(12_000) {
                    while (!withContext(Dispatchers.IO) {
                        java.nio.file.Files.readAllLines(Path.of(PathManager.getLogPath(),"idea.log"))
                            .any { "prediction finished id=" + completedId + " complete=true" in it }
                    }) delay(25)
                }
                check(blockInlays() > baseBlocks && document.text == docBefore)
                log.info("PHASE21 rendered three lines before accept ms=" + elapsed() +
                    " blocks=" + (blockInlays() - baseBlocks) + " text=" + preview().replace("\n", "|"))
                capture("phase21-all-three")
                var consumed = ""
                var remaining = expected
                repeat(3) { index ->
                    predictionText(remaining)
                    withTimeout(12_000) { while (!enabled()) delay(10) }
                    val part = if (index == 0) expected.substringBefore('\n')
                        else "\n" + remaining.drop(1).substringBefore('\n')
                    val acceptTime = System.nanoTime()
                    action(acceptId)
                    consumed += part
                    remaining = remaining.drop(part.length)
                    check(document.text == multi + " " + consumed + tail)
                    log.info("PHASE21 Tab " + (index + 1) + " ms=" + (System.nanoTime()-acceptTime)/1e6 +
                        " document=" + consumed.replace("\n", "|") + " remaining=" + preview().replace("\n", "|"))
                    if (index < 2) {
                        check(preview().trimEnd() == remaining)
                        check(blockInlays() > baseBlocks)
                        capture("phase21-after-" + (index + 1))
                    }
                }
                val ids = withContext(Dispatchers.IO) { predictionIds().drop(beforeRequests) }
                check(ids.size == 1) { "Multiple prediction requests: " + ids }
                log.info("PHASE21 three native accepts PASS id=" + ids.single())
                action(com.intellij.openapi.actionSystem.IdeActions.ACTION_UNDO)
                check(document.text == multi + " int temp = a;\n    a = b;" + tail)
                action(com.intellij.openapi.actionSystem.IdeActions.ACTION_REDO)
                check(document.text == multi + " " + expected + tail)
                log.info("PHASE21 partial-accept undo/redo PASS")

                prepare(multi, tail)
                val streamingBase = withContext(Dispatchers.IO) { predictionIds().size }
                typed.actionPerformed(editor, ' ', context)
                withTimeout(12_000) { while (!enabled()) delay(10) }
                check(preview().trimEnd() != expected) { "Streaming test reached completion before the first line" }
                action(acceptId)
                check(document.text == multi + " int temp = a;" + tail)
                predictionText("\n    a = b;\n    b = temp;")
                check(withContext(Dispatchers.IO) { predictionIds().size } == streamingBase + 1)
                log.info("PHASE21 in-flight acceptance and continuing preview PASS")

                val square = "int square(int x) {\n    return"
                prepare(square, "")
                typed.actionPerformed(editor, ' ', context)
                predictionText("x * x;\n}")
                withTimeout(12_000) { while (!enabled()) delay(10) }
                action(acceptId)
                withTimeout(12_000) { while (!enabled()) delay(10) }
                action(acceptId)
                check(document.text == square + " x * x;\n}")
                log.info("PHASE21 short-budget closure and terminal preview PASS")

                prepare(prefix, stop)
                val manualBase = inlays()
                typed.actionPerformed(editor, ' ', context)
                waitForInlay(manualBase)
                typed.actionPerformed(editor, '4', context)
                withTimeout(12_000) { while (!enabled()) delay(10) }
                action("InsertInlineCompletionAction")
                check(document.text == prefix + " 42" + stop)
                log.info("PHASE2 matching typing PASS")

                prepare(prefix, stop)
                val conflictBase = inlays()
                typed.actionPerformed(editor, ' ', context)
                waitForInlay(conflictBase)
                typed.actionPerformed(editor, '7', context)
                delay(100)
                action("InsertInlineCompletionAction")
                check(document.text == prefix + " 7" + stop)
                log.info("PHASE2 conflicting typing rejects stale suggestion PASS")

                prepare(prefix, stop)
                val baseStale = inlays()
                typed.actionPerformed(editor,' ',context)
                delay(225)
                caret.moveToOffset(prefix.length - 1)
                delay(1100)
                check(document.text == prefix + " " + stop)
                log.info("ALPHA stale inlays=" + inlays() + " baseline=" + baseStale)
                check(inlays() <= baseStale)
                val header = LocalFileSystem.getInstance().refreshAndFindFileByPath("$base/phase2_fixture.hpp")
                    ?: error("Header fixture missing")
                val headerDoc = FileDocumentManager.getInstance().getDocument(header) ?: error("Header document missing")
                val cross = "#include \"phase2_fixture.hpp\"\n// Call helper with the literal 42.\nint cross() { return helper("
                val crossTail = "); }\n"
                prepare(cross, crossTail)
                val crossBase = inlays()
                typed.actionPerformed(editor, ' ', context)
                waitForInlay(crossBase)
                val cachedContext = ContextCache(project)
                val psi = PsiManager.getInstance(project).findFile(file) ?: error("PSI unavailable")
                val priorFacts = cachedContext.capture(psi, document, document.modificationStamp, caret.offset)
                    ?: error("Facts unavailable")
                check(priorFacts.facts.any { it.source.file == header && it.text.contains("int helper(int value)") })
                WriteCommandAction.runWriteCommandAction(project, Runnable {
                    headerDoc.setText("double helper(double value);\n")
                })
                delay(200)
                action("InsertInlineCompletionAction")
                check(document.text == cross + " " + crossTail)
                val updatedFacts = cachedContext.capture(psi, document, document.modificationStamp, caret.offset)
                    ?: error("Updated facts unavailable")
                check(updatedFacts.facts.any { it.source.file == header && it.text.contains("double helper(double value)") })
                check(updatedFacts.facts.none { it.source.file == header && it.text.contains("int helper(int value)") })
                log.info("PHASE2 unsaved dependency change rejects stale suggestion and refreshes exact facts PASS")

                prepare("void example() { ret", " }")
                action("CodeCompletion")
                delay(1200)
                log.info("ALPHA native lookup=" + (LookupManager.getActiveLookup(editor) != null))
                LookupManager.hideActiveLookup(project)
                prepare("", "")
                action("EditorTab")
                check(document.text.isNotEmpty() && document.text.isBlank())
                log.info("PHASE2 native Tab fallback PASS")
                val shiftTab = KeymapManager.getInstance().activeKeymap.getActionIds(KeyStroke.getKeyStroke("shift TAB"))
                check("EditorUnindentSelection" in shiftTab)
                val indentHead = "void indent_probe() {\n"
                val indentBody = "                int fixture = 0;"
                val indentTail = "\n}\n"
                prepare(indentHead + indentBody, indentTail)
                PsiDocumentManager.getInstance(project).commitDocument(document)
                editor.selectionModel.setSelection(indentHead.length, indentHead.length + indentBody.length)
                val beforeUnindent = document.textLength
                action("EditorUnindentSelection")
                withTimeout(1500) { while (document.textLength >= beforeUnindent) delay(25) }
                check(document.text.startsWith(indentHead) && document.text.endsWith(indentTail) &&
                    document.text.removePrefix(indentHead).removeSuffix(indentTail).trimStart() == "int fixture = 0;")
                editor.selectionModel.removeSelection()
                log.info("PHASE21 native Shift+Tab fallback PASS")
                val pairPrefix = "void pair_probe() {\n    call"
                val pairSuffix = "\n}\n"
                prepare(pairPrefix, pairSuffix)
                PsiDocumentManager.getInstance(project).commitDocument(document)
                typed.actionPerformed(editor, '(', context)
                check(document.text == pairPrefix + "()" + pairSuffix && caret.offset == pairPrefix.length + 1)
                log.info("PHASE21 native auto-pair PASS")
                prepare("", "")
                val templates = TemplateManager.getInstance(project)
                val template = templates.createTemplate("phase2", "test")
                template.addTextSegment("int ")
                template.addVariable("NAME", "\"value\"", "\"value\"", true)
                template.addVariableSegment("NAME")
                template.addTextSegment(" = 42;")
                WriteCommandAction.runWriteCommandAction(project, Runnable { templates.startTemplate(editor, template) })
                check(templates.getActiveTemplate(editor) != null)
                action("NextTemplateVariable")
                check(templates.getActiveTemplate(editor) == null)
                check(document.text == "int value = 42;")
                log.info("PHASE2 native Live Template Tab PASS")
                val worker = withContext(Dispatchers.IO) {
                    val diagnostic = java.nio.file.Files.readString(Path.of(PathManager.getLogPath(),"idea.log"))
                    val pid = Regex("NPU-Coder ready pid=(\\d+)").findAll(diagnostic).last().groupValues[1].toLong()
                    ProcessHandle.of(pid).orElseThrow().also {
                        check(it.parent().orElseThrow().pid() == ProcessHandle.current().pid())
                    }
                }
                prepare(prefix, stop)
                val beforeFault = inlays()
                typed.actionPerformed(editor, ' ', context)
                // The request has cleared the debounce and usually entered prefill.
                delay(260)
                check(worker.destroy())
                withContext(Dispatchers.IO) { worker.onExit().get(5,java.util.concurrent.TimeUnit.SECONDS) }
                waitForInlay(beforeFault)
                withTimeout(12_000) { while (!enabled()) delay(10) }
                action("InsertInlineCompletionAction")
                check(document.text == prefix + " 42" + stop)
                log.info("PHASE2 in-flight failure recovery PASS")
                log.info("ALPHA editor PASS")
            }
        } catch (_: TimeoutCancellationException) {
            log.warn("PHASE2 smoke timed out waiting for an inlay")
        } catch (failure: Exception) {
            log.warn("ALPHA smoke FAILED",failure)
        }
    }
}




