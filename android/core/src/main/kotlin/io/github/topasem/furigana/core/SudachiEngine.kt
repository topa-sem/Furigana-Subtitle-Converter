package io.github.topasem.furigana.core

import com.worksap.nlp.sudachi.Config
import com.worksap.nlp.sudachi.Dictionary
import com.worksap.nlp.sudachi.DictionaryFactory
import com.worksap.nlp.sudachi.Tokenizer
import java.io.Closeable
import java.nio.file.Path

/**
 * Readings from Sudachi (the Java implementation) in long-unit mode (C), with the same plugins
 * and the same SudachiDict dictionary as SudachiPy, so readings match the desktop converter.
 *
 * The dictionary file (system_core.dic, ~200 MB) is memory-mapped, not read into memory.
 * Loading takes a moment, so create one engine and share it; it is safe to use from several
 * threads.
 */
class SudachiEngine(dictionaryFile: Path) : ReadingEngine, Closeable {
    override val name: String = "sudachi"

    private val dictionary: Dictionary =
        DictionaryFactory().create(Config.defaultConfig().systemDictionary(dictionaryFile))

    // Tokenizers keep per-call state, so each thread gets its own.
    private val tokenizer = ThreadLocal.withInitial { dictionary.create() }

    override fun tokenize(text: String): List<Token> =
        tokenizer.get().tokenize(Tokenizer.SplitMode.C, text).map { m ->
            val pos = m.partOfSpeech()
            Token(m.surface(), m.readingForm(), pos.take(2).joinToString("-"))
        }

    override fun close() = dictionary.close()
}
