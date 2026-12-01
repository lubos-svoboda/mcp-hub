package cz.lubos.mcphub.jira

import cz.lubos.mcphub.config.JiraProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class AttachmentDirectoryTest {

    @TempDir
    lateinit var root: Path

    private val now = Instant.parse("2026-11-30T10:00:00Z")

    private fun directory(clientDirectory: String? = null, maxBytes: Long = 1_000) =
        AttachmentDirectory(
            JiraProperties(attachmentDir = root.toString(), clientAttachmentDir = clientDirectory, maxAttachmentBytes = maxBytes),
            Clock.fixed(now, ZoneOffset.UTC),
        )

    @Test
    fun `a download is named after the attachment and written whole`() {
        val file = directory().download("44891", "basket: v2?.png", 3) { target -> Files.write(target, byteArrayOf(1, 2, 3)) }

        assertThat(file).isEqualTo(root.toRealPath().resolve("downloads").resolve("44891-basket_ v2_.png"))
        assertThat(Files.readAllBytes(file)).containsExactly(1, 2, 3)
        assertThat(Files.list(root.resolve("downloads")).use { it.toList() }).containsExactly(file)
    }

    @Test
    fun `an attachment already downloaded is not fetched again`() {
        val attachments = directory()
        attachments.download("44891", "a.png", 3) { target -> Files.write(target, byteArrayOf(1, 2, 3)) }

        var fetched = false
        attachments.download("44891", "a.png", 3) { fetched = true }

        assertThat(fetched).isFalse()
    }

    @Test
    fun `a failed download leaves nothing behind`() {
        assertThrows<IllegalStateException> { directory().download("44891", "a.png", 3) { error("Jira answered HTTP 404") } }

        assertThat(Files.list(root.resolve("downloads")).use { it.toList() }).isEmpty()
    }

    @Test
    fun `a download shorter or longer than Jira says is refused and leaves nothing behind`() {
        val failure = assertThrows<IllegalStateException> { directory().download("44891", "a.png", 3) { Files.write(it, byteArrayOf(1, 2)) } }

        assertThat(failure.message).isEqualTo("The download of a.png has 2 bytes instead of the 3 Jira reports; try again.")
        assertThat(Files.list(root.resolve("downloads")).use { it.toList() }).isEmpty()
    }

    @Test
    fun `an attachment above the limit is refused`() {
        val failure = assertThrows<IllegalArgumentException> { directory(maxBytes = 2).download("1", "a.png", 3) {} }

        assertThat(failure.message).isEqualTo("a.png has 3 bytes, more than the 2 bytes an attachment may have here.")
    }

    @Test
    fun `a file to upload is found relative to the folder, inside the hub or as the clients see it`() {
        Files.createDirectories(root.resolve("reports"))
        val file = Files.writeString(root.resolve("reports/week.txt"), "x").toRealPath()
        val attachments = directory(clientDirectory = "D:\\work\\jira-files\\")

        assertThat(attachments.fileToUpload("reports/week.txt")).isEqualTo(file)
        assertThat(attachments.fileToUpload(file.toString())).isEqualTo(file)
        assertThat(attachments.fileToUpload("d:/work/jira-files/reports/week.txt")).isEqualTo(file)
        assertThat(attachments.clientPath(file)).isEqualTo("D:\\work\\jira-files\\reports\\week.txt")
        assertThat(directory(clientDirectory = "/home/alex/jira-files").clientPath(file)).isEqualTo("/home/alex/jira-files/reports/week.txt")
    }

    @Test
    fun `a file outside the folder is refused, however it is named`(@TempDir outside: Path) {
        Files.writeString(outside.resolve("secret.txt"), "x")
        val attachments = directory()

        assertThat(assertThrows<IllegalArgumentException> { attachments.fileToUpload(outside.resolve("secret.txt").toString()) }.message)
            .contains("lies outside the attachment folder")
        val relative = root.relativize(outside.resolve("secret.txt")).toString()
        assertThat(assertThrows<IllegalArgumentException> { attachments.fileToUpload(relative) }.message)
            .contains("lies outside the attachment folder")
    }

    @Test
    fun `a link inside the folder cannot lead out of it`(@TempDir outside: Path) {
        val secret = Files.writeString(outside.resolve("secret.txt"), "x")
        val link = root.resolve("link.txt")
        assumeTrue(runCatching { Files.createSymbolicLink(link, secret) }.isSuccess, "This system does not let the test create a symbolic link.")

        assertThat(assertThrows<IllegalArgumentException> { directory().fileToUpload("link.txt") }.message)
            .contains("lies outside the attachment folder")
    }

    @Test
    fun `old downloads are removed and newer ones and files to upload stay`() {
        val attachments = directory()
        val old = attachments.download("1", "old.png", 1) { Files.write(it, byteArrayOf(1)) }
        val recent = attachments.download("2", "recent.png", 1) { Files.write(it, byteArrayOf(1)) }
        val toUpload = Files.writeString(root.resolve("upload.txt"), "x")
        Files.setLastModifiedTime(old, FileTime.from(now.minus(Duration.ofHours(25))))
        Files.setLastModifiedTime(toUpload, FileTime.from(now.minus(Duration.ofDays(10))))

        attachments.removeOldDownloads()

        assertThat(old).doesNotExist()
        assertThat(recent).exists()
        assertThat(toUpload).exists()
    }

    @Test
    fun `without a folder the attachment tools say how to turn them on`() {
        val attachments = AttachmentDirectory(JiraProperties(), Clock.systemUTC())

        assertThat(assertThrows<IllegalStateException> { attachments.fileToUpload("a.txt") }.message)
            .isEqualTo("Jira attachments are off: set mcp-hub.jira.attachment-dir to the folder they pass through.")
        attachments.removeOldDownloads()
    }

    @Test
    fun `a folder that does not exist stops the start`() {
        val failure = assertThrows<IllegalArgumentException> {
            AttachmentDirectory(JiraProperties(attachmentDir = root.resolve("missing").toString()), Clock.systemUTC())
        }

        assertThat(failure.message).endsWith("does not exist or the hub may not write to it.")
    }
}
