package com.kdh.carculator.voice

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/** PRD v2 "Privacy": no transcript, hypothesis or trace is logged in any build. */
class NoTranscriptLoggingTest {
    @Test fun voiceCodeNeverLogsOrPrints() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/java/com/kdh/carculator") }.firstOrNull { it.isDirectory }
            ?: File("src/main/java/com/kdh/carculator")
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { "/voice/" in it.path || it.name.startsWith("Voice") || it.name == "MainActivity.kt" ||
                it.name == "AddOdometerActivity.kt" }.toList()
        assertWithMessage("voice sources found").that(files.size).isAtLeast(10)
        val forbidden = Regex("""\b(Log\.[vdiwe]|Log\.wtf|println|printStackTrace|System\.(out|err))\b""")
        for (file in files) {
            file.readLines().forEachIndexed { index, line ->
                assertWithMessage("${file.name}:${index + 1} must not log").that(forbidden.containsMatchIn(line)).isFalse()
            }
        }
    }
}
