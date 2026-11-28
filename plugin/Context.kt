// SPDX-License-Identifier: AGPL-3.0-only
package npucoder

import com.intellij.lang.LanguageUtil
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import java.util.LinkedHashMap

internal data class SourceVersion(
    val file: VirtualFile, val url: String, val vfs: Long, val document: Document?, val stamp: Long?
) {
    fun valid(): Boolean {
        if (!file.isValid || file.url != url || file.modificationStamp != vfs) return false
        val current = FileDocumentManager.getInstance().getCachedDocument(file)
        return if (current === document) current?.modificationStamp == stamp
        else current == null && document?.modificationStamp == stamp
    }

    companion object {
        fun capture(file: VirtualFile): SourceVersion {
            val document = FileDocumentManager.getInstance().getCachedDocument(file)
            return SourceVersion(file, file.url, file.modificationStamp, document, document?.modificationStamp)
        }
    }
}

internal data class Fact(val source: SourceVersion, val range: TextRange, val text: String)
internal data class SemanticSource(
    val version: SourceVersion, val range: TextRange, val code: String, val module: String?
)
internal enum class SemanticKind { INFERENCE, INTENT }
internal data class SemanticEntry(
    val source: SemanticSource, val kind: SemanticKind, val text: String
)

internal data class EditorContext(
    val prefix: String, val suffix: String, val language: String, val file: VirtualFile,
    val rootVersion: Long, val offset: Int, val facts: List<Fact>, val semanticSource: SemanticSource?
) {
    val dependencies = facts.map { it.source }.filter { it.file != file }.distinct()

    fun enrichment(): String = facts.asSequence()
        .filter { it.source.file != file ||
            (it.range.endOffset <= offset - prefix.length || it.range.startOffset >= offset + suffix.length) }
        .map { it.text }
        .distinct()
        .take(3)
        .joinToString(separator = "\n", postfix = if (facts.isEmpty()) "" else "\n")
        .takeIf { it.length <= 480 }.orEmpty()
}

internal class ContextCache(private val project: Project) {
    private data class Key(val source: SourceVersion, val offset: Int, val roots: Long)
    private data class Facts(val language: String, val items: List<Fact>, val semanticScope: SemanticSource?)
    private data class SymbolKey(val source: SourceVersion, val range: TextRange)
    private val symbols = LinkedHashMap<SymbolKey, Fact>(64, 0.75f, true)
    private val facts = LinkedHashMap<Key, Facts>(32, 0.75f, true)
    private val semantics = LinkedHashMap<Pair<VirtualFile, Int>, SemanticEntry>(32, 0.75f, true)

    fun rootVersion(): Long = ProjectRootManager.getInstance(project).modificationCount

    suspend fun capture(file: PsiFile, document: Document, stamp: Long, offset: Int): EditorContext? = readAction {
        val virtualFile = file.virtualFile ?: return@readAction null
        val chars = document.immutableCharSequence
        if (document.modificationStamp != stamp || offset !in 1..chars.length || !virtualFile.isValid)
            return@readAction null
        var start = (offset - 768).coerceAtLeast(0)
        if (Character.isLowSurrogate(chars[start])) start++
        var end = (offset + 256).coerceAtMost(chars.length)
        if (end < chars.length && Character.isLowSurrogate(chars[end])) end--
        val prefix = chars.subSequence(start, offset).toString()
        val suffix = chars.subSequence(offset, end).toString()
        val key = Key(SourceVersion.capture(virtualFile), offset, rootVersion())
        val committed = PsiDocumentManager.getInstance(project).isCommitted(document)
        val derived = if (committed && !DumbService.isDumb(project)) synchronized(this) {
            facts[key]?.takeIf { entry -> entry.items.all { it.source.valid() } }
        } ?: deriveSafely(file, key, chars)?.also { entry ->
            synchronized(this) {
                facts[key] = entry
                if (facts.size > 24) facts.remove(facts.keys.first())
            }
        } else null
        val language = derived?.language ?: LanguageUtil.getFileLanguage(virtualFile)?.id ?: file.language.id
        EditorContext(prefix, suffix, language.take(40), virtualFile, key.roots, offset,
            derived?.items.orEmpty(), derived?.semanticScope)
    }

    private fun deriveSafely(file: PsiFile, key: Key, chars: CharSequence): Facts? = try {
        derive(file, key, chars)
    } catch (_: IndexNotReadyException) {
        null
    }

    private fun derive(file: PsiFile, key: Key, chars: CharSequence): Facts {
        val offset = (key.offset - 1).coerceAtLeast(0)
        val leaf = file.viewProvider.findElementAt(offset) ?: file.findElementAt(offset)
        val parents = generateSequence(leaf) { it.parent }.take(12).toList()
        val scopes = parents.filterIsInstance<PsiNamedElement>().filterNot { it is PsiFile }
        val references = ArrayList<PsiElement>()
        // Examine the immediate left context. Resolve each PSI element at most once.
        var cursor = offset
        var probes = 0
        while (cursor >= (offset - 96).coerceAtLeast(0) && probes++ < 24 && references.size < 4) {
            val token = file.findElementAt(cursor) ?: break
            for (candidate in listOfNotNull(token, token.parent)) {
                val range = candidate.textRange ?: continue
                if (range.length > 120) continue
                val target = candidate.reference?.resolve() ?: continue
                if (target !in references) references.add(target)
            }
            cursor = (token.textRange ?: break).startOffset - 1
        }
        val items = (references + scopes).asSequence().mapNotNull(::exactFact).distinct().take(6).toList()
        val headerFacts = if (items.none { it.source.file != key.source.file })
            localHeaderFacts(key.source.file, chars, key.offset) else emptyList()
        val scope = scopes.firstNotNullOfOrNull { it.textRange?.takeIf { range -> range.length in 24..280 } }
        val semanticRange = scope ?: if (chars.length in 24..280) TextRange(0, chars.length) else null
        val semantic = semanticRange?.takeIf { it.endOffset <= chars.length }?.let {
            SemanticSource(key.source, it, chars.subSequence(it.startOffset, it.endOffset).toString(),
                ModuleUtilCore.findModuleForFile(key.source.file, project)?.name)
        }
        val injected = InjectedLanguageManager.getInstance(project).findInjectedElementAt(file, offset)
        return Facts(injected?.language?.id ?: leaf?.language?.id ?: file.language.id, (items + headerFacts).take(6), semantic)
    }

    /**
     * Some C/C++ PSI implementations expose no resolvable reference here. A literal
     * sibling header gives exact source evidence, without simulating compiler lookup.
     */
    private fun localHeaderFacts(file: VirtualFile, chars: CharSequence, offset: Int): List<Fact> {
        if (file.extension?.lowercase() !in setOf("c", "cc", "cpp", "cxx", "h", "hpp", "hh")) return emptyList()
        val left = chars.subSequence((offset - 96).coerceAtLeast(0), offset)
        val wanted = NAME.findAll(left).map { it.value }.filter { it.length >= 3 }.toSet()
        if (wanted.isEmpty()) return emptyList()
        val parent = file.parent ?: return emptyList()
        val headers = INCLUDE.findAll(chars.subSequence(0, minOf(chars.length, 2048)))
            .mapNotNull { parent.findChild(it.groupValues[1]) }.distinct().take(3)
        val result = mutableListOf<Fact>()
        for (header in headers) {
            if (!header.isValid || header.isDirectory || header.length > 16384 ||
                !ProjectRootManager.getInstance(project).fileIndex.isInContent(header)) continue
            val version = SourceVersion.capture(header)
            val contents = version.document?.immutableCharSequence ?: LoadTextUtil.loadText(header, 16384)
            if (contents.length > 16384) continue
            var start = 0
            for (line in contents.splitToSequence('\n')) {
                val declaration = line.trim()
                if (declaration.length in 5..145 && declaration.endsWith(";") && !declaration.startsWith("//") &&
                    DECLARATION.findAll(declaration).any { it.groupValues[1] in wanted }) {
                    result.add(Fact(version, TextRange.from(start, line.length), line))
                    if (result.size == 3) return result
                }
                start += line.length + 1
            }
        }
        return result
    }

    private companion object {
        val INCLUDE = Regex("""(?m)^[ \t]*#[ \t]*include[ \t]+"([A-Za-z0-9_.-]+\.(?:h|hpp|hh))" """.trimEnd())
        val NAME = Regex("""[A-Za-z_][A-Za-z0-9_]*""")
        val DECLARATION = Regex("""\b([A-Za-z_][A-Za-z0-9_]*)[ \t]*\(""")
    }

    private fun exactFact(element: PsiElement): Fact? {
        val file = element.containingFile?.virtualFile ?: return null
        if (!ProjectRootManager.getInstance(project).fileIndex.isInContent(file)) return null
        val source = SourceVersion.capture(file)
        val doc = source.document
        if (doc != null && !PsiDocumentManager.getInstance(project).isCommitted(doc)) return null
        val range = element.textRange ?: return null
        if (range.length !in 2..2400) return null
        val key = SymbolKey(source, range)
        synchronized(this) { symbols[key] }?.let { return it }
        val snapshot = doc?.immutableCharSequence ?: element.containingFile.viewProvider.contents
        if (range.endOffset > snapshot.length) return null
        val raw = snapshot.subSequence(range.startOffset, range.endOffset)
        val line = raw.lineSequence().first().trimEnd()
        if (line.length !in 3..145 || raw.length != line.length && !line.endsWith("{") && !line.endsWith(":"))
            return null
        return Fact(source, TextRange.from(range.startOffset, line.length), line).also {
            synchronized(this) {
                symbols[key] = it
                if (symbols.size > 64) symbols.remove(symbols.keys.first())
            }
        }
    }

    @Synchronized
    fun invalidate(file: VirtualFile) {
        facts.entries.removeIf { (key, value) -> key.source.file == file || value.items.any { it.source.file == file } }
        symbols.entries.removeIf { it.key.source.file == file }
        semantics.entries.removeIf { it.key.first == file }
    }

    @Synchronized
    fun publish(entry: SemanticEntry) {
        if (!entry.source.version.valid()) return
        semantics[entry.source.version.file to entry.source.range.startOffset] = entry
        if (semantics.size > 24) semantics.remove(semantics.keys.first())
    }

    @Synchronized
    fun contains(source: SemanticSource): Boolean =
        semantics[source.version.file to source.range.startOffset]?.source == source && source.version.valid()

    @Synchronized
    fun semantic(source: SemanticSource): SemanticEntry? =
        semantics[source.version.file to source.range.startOffset]?.takeIf { it.source == source && source.version.valid() }

    @Synchronized
    fun clear() {
        facts.clear()
        symbols.clear()
        semantics.clear()
    }
}

