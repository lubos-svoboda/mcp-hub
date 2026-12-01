package cz.lubos.mcphub.jira

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.config.JiraProperties
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.time.Clock
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries

/**
 * The folder Jira attachments pass through. Clients put files to upload anywhere in it; downloads land
 * in its downloads folder. Every client session shares it, so a download is named after the attachment's
 * id, which Jira never reuses, and is written under a temporary name first, so nobody reads half a file.
 */
@Component
class AttachmentDirectory internal constructor(
    private val properties: JiraProperties,
    private val clock: Clock,
) {

    @Autowired
    constructor(hubProperties: HubProperties) : this(hubProperties.jira, Clock.systemUTC())

    private val logger = LoggerFactory.getLogger(this.javaClass)

    /** Checked at the start, so a wrong path stops the hub instead of failing the first attachment. */
    private val root: Path? = properties.attachmentDir?.let { configured ->
        val directory = Path.of(configured).toAbsolutePath().normalize()
        require(directory.isDirectory() && Files.isWritable(directory)) {
            "mcp-hub.jira.attachment-dir $directory does not exist or the hub may not write to it."
        }
        Files.createDirectories(directory.resolve(DOWNLOADS))
        directory.toRealPath()
    }

    /**
     * Stores one attachment, unless an earlier download of the same one is still there. [write] fills
     * the temporary file it is given.
     */
    fun download(attachmentId: String, fileName: String, size: Long, write: (Path) -> Unit): Path {
        val downloads = requireRoot().resolve(DOWNLOADS)
        requireWithinLimit(size, fileName)
        val target = downloads.resolve("$attachmentId-${safeFileName(fileName)}")
        if (target.isRegularFile() && Files.size(target) == size) {
            // Read again, so it counts as new for the clean-up.
            Files.setLastModifiedTime(target, FileTime.from(clock.instant()))
            return target
        }
        val temporary = Files.createTempFile(downloads, ".$attachmentId-", ".part")
        try {
            write(temporary)
            val written = Files.size(temporary)
            check(written == size) { "The download of $fileName has $written bytes instead of the $size Jira reports; try again." }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        return target
    }

    /**
     * A file to upload, named relative to the folder, by its path inside the hub, or by its path as the
     * clients see the folder. Whatever the name, the file must lie inside the folder.
     */
    fun fileToUpload(name: String): Path {
        val directory = requireRoot()
        val candidate = clientRelative(name)?.let(directory::resolve) ?: directory.resolve(name)
        require(candidate.normalize().isRegularFile()) { "No file $name in the attachment folder ${clientPath(directory)}." }
        // The real path follows links, so a link inside the folder cannot lead out of it.
        val file = candidate.toRealPath()
        require(file.startsWith(directory)) { "$name lies outside the attachment folder ${clientPath(directory)}." }
        requireWithinLimit(Files.size(file), name)
        return file
    }

    fun delete(file: Path) {
        Files.deleteIfExists(file)
    }

    /** The path a client reads the file under. */
    fun clientPath(file: Path): String {
        val clientDirectory = properties.clientAttachmentDir?.trimEnd('/', '\\') ?: return file.toString()
        // Written with the separator the configured path uses, so a Windows client gets a Windows path.
        val separator = if ('\\' in clientDirectory && '/' !in clientDirectory) "\\" else "/"
        val relative = requireRoot().relativize(file).joinToString(separator)
        return if (relative.isEmpty()) clientDirectory else "$clientDirectory$separator$relative"
    }

    /** Nothing tells the hub when a client has read a download, so downloads are kept for a while. */
    @Scheduled(initialDelay = 60, fixedDelay = 60 * 60, timeUnit = TimeUnit.SECONDS)
    fun removeOldDownloads() {
        val downloads = root?.resolve(DOWNLOADS) ?: return
        val oldest = clock.instant().minus(Duration.ofHours(properties.downloadRetentionHours))
        val removed = downloads.listDirectoryEntries()
            .filter { file -> file.isRegularFile() && Files.getLastModifiedTime(file).toInstant().isBefore(oldest) }
            .onEach(Files::deleteIfExists)
        if (removed.isNotEmpty()) {
            logger.info("Removed {} Jira downloads older than {} hours", removed.size, properties.downloadRetentionHours)
        }
    }

    private fun requireRoot(): Path = checkNotNull(root) {
        "Jira attachments are off: set mcp-hub.jira.attachment-dir to the folder they pass through."
    }

    private fun requireWithinLimit(size: Long, name: String) =
        require(size <= properties.maxAttachmentBytes) {
            "$name has $size bytes, more than the ${properties.maxAttachmentBytes} bytes an attachment may have here."
        }

    /** The part of a client's path below the folder, compared as text: the hub may run on another system. */
    private fun clientRelative(name: String): String? {
        val clientDirectory = properties.clientAttachmentDir?.replace('\\', '/')?.trimEnd('/') ?: return null
        val normalized = name.replace('\\', '/')
        return normalized.takeIf { it.startsWith("$clientDirectory/", ignoreCase = true) }?.substring(clientDirectory.length + 1)
    }

    private fun safeFileName(fileName: String): String =
        fileName.map { character -> if (character in UNSAFE_CHARACTERS || character.isISOControl()) '_' else character }
            .joinToString("")
            .trim()
            .take(MAX_FILE_NAME_LENGTH)
            .ifEmpty { "attachment" }

    private companion object {
        const val DOWNLOADS = "downloads"
        const val UNSAFE_CHARACTERS = "\\/:*?\"<>|"
        const val MAX_FILE_NAME_LENGTH = 150
    }
}
