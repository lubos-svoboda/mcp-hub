package cz.lubos.mcphub.target

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** What the user chose on the status page. [profile] is null while every environment is offered. */
data class AvailabilityChoice(val profile: String? = null, val switchedOff: Set<String> = emptySet())

/** Keeps the choice in [directory] across restarts, as JSON in UTF-8. */
class AvailabilityChoiceFile(directory: Path) {

    private val file = directory.toAbsolutePath().normalize().resolve("availability.json")
    private val objectMapper = ObjectMapper()

    /** Null when nothing was chosen yet. Throws an [IOException] when the file cannot be read. */
    fun read(): AvailabilityChoice? {
        if (!file.exists()) {
            return null
        }
        val saved = objectMapper.readTree(file.readText())
        if (!saved.isObject) {
            throw IOException("$file holds no JSON object")
        }
        return AvailabilityChoice(
            profile = saved["profile"]?.textValue(),
            switchedOff = saved["switchedOff"]?.mapNotNull { it.textValue() }.orEmpty().toSet(),
        )
    }

    /** Replaces the file as a whole, so a failure leaves the previous choice in it. */
    fun write(choice: AvailabilityChoice) {
        Files.createDirectories(file.parent)
        val temporary = file.resolveSibling("${file.fileName}.part")
        try {
            // The container may run as another user than before, who cannot write into a file left behind.
            temporary.deleteIfExists()
            temporary.writeText(
                objectMapper.writeValueAsString(mapOf("profile" to choice.profile, "switchedOff" to choice.switchedOff.sorted())),
            )
            replaceWith(temporary)
        } finally {
            temporary.deleteIfExists()
        }
    }

    /** Windows refuses to replace a file another program has open, such as a virus scanner, so it gets a few tries. */
    private fun replaceWith(temporary: Path) {
        repeat(REPLACE_ATTEMPTS - 1) {
            try {
                move(temporary)
                return
            } catch (_: FileSystemException) {
                Thread.sleep(PAUSE_BETWEEN_ATTEMPTS_MILLIS)
            }
        }
        move(temporary)
    }

    private fun move(temporary: Path) {
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val REPLACE_ATTEMPTS = 5
        const val PAUSE_BETWEEN_ATTEMPTS_MILLIS = 100L
    }
}
