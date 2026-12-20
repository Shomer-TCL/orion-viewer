package universe.constellation.orion.viewer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import universe.constellation.orion.viewer.android.isContentUri
import java.io.File
import java.util.Locale

/*
 * Local copies of content:// sources the engines can't read by path, e.g. files on a network
 * share or inside an archive:
 *
 *     cache/content/<authority>/<uri key>/<display name>
 *                                        /.source
 *
 * The uri key is a hash of the uri without its query: the last segment alone is only the file
 * name for path-based providers, and two books called the same would share a copy. The copy
 * keeps the display name, the book parameters are found by it. The `.source` stamp holds the
 * size and modification time of the source and is written once the copy is complete; a copy is
 * reused only while both match. The stamp's own time is the last use, the cleanup goes by it.
 */

/** After each new copy the older ones are removed, least recently used first, down to this. */
const val CONTENT_COPIES_LIMIT_BYTES = 512L shl 20

private const val STAMP = ".source"
private val activeReads = mutableMapOf<File, Int>()

private fun File.isUnder(parent: File): Boolean = path.startsWith(parent.path + File.separator)

/** The caller transfers this lease to the native controller after a successful open. */
@Synchronized
internal fun Context.pinContentCopy(file: File): java.io.Closeable? {
    val cacheRoot = cacheContentFolder()
    val entry = file.canonicalFile
    if (!entry.isUnder(cacheRoot.canonicalFile)) return null
    activeReads[entry] = (activeReads[entry] ?: 0) + 1
    val released = java.util.concurrent.atomic.AtomicBoolean(false)
    return java.io.Closeable {
        if (released.compareAndSet(false, true)) releaseContentCopy(entry)
    }
}

@Synchronized
private fun releaseContentCopy(entry: File) {
    val count = activeReads[entry] ?: return
    if (count == 1) activeReads.remove(entry) else activeReads[entry] = count - 1
}

@Synchronized
internal fun Context.acquireValidTmpCopy(fileInfo: FileInfo): Pair<File, java.io.Closeable>? {
    val copy = getValidTmpCopy(fileInfo) ?: return null
    return copy to (pinContentCopy(copy) ?: return null)
}

fun Context.cacheContentFolder(): File = File(cacheDir, ContentResolver.SCHEME_CONTENT)

private fun Context.copyFolderFor(fileInfo: FileInfo?): File {
    val contentFolder = cacheContentFolder()
    if (fileInfo == null) return contentFolder
    val authority = fitFileName(fileInfo.uri.authority ?: "_")
    return File(File(contentFolder, authority), uriKey(fileInfo.uri))
}

private fun uriKey(uri: Uri): String =
    sha1Hex(uri.buildUpon().clearQuery().fragment(null).build().toString()).take(16)

fun FileInfo.canHaveStableCopy(): Boolean {
    val displayName = name
    if (size == 0L || displayName.isNullOrBlank() || !uri.isContentUri) return false
    // The stable payload and its stamp must be distinct regular children of the cache entry.
    return displayName != STAMP && displayName != "." && displayName != ".."
}

private fun FileInfo.stamp(): String = "$size ${lastModified ?: "unknown"}"

/** The copy of [fileInfo] made earlier, if it's complete and the source hasn't changed since. */
@Synchronized
fun Context.getValidTmpCopy(fileInfo: FileInfo): File? {
    if (!fileInfo.canHaveStableCopy()) return null
    val folder = copyFolderFor(fileInfo)
    val copy = File(folder, fitFileName(fileInfo.name!!))
    if (!copy.exists() || copy.length() != fileInfo.size) return null
    val stamp = File(folder, STAMP)
    val recorded = try {
        stamp.readText()
    } catch (e: Exception) {
        return null
    }
    if (recorded != fileInfo.stamp()) return null
    stamp.setLastModified(System.currentTimeMillis())
    return copy
}

@Synchronized
internal fun Context.createTmpFile(fileInfo: FileInfo?, extension: String): File {
    val fileFolder = copyFolderFor(fileInfo)
    fileFolder.mkdirs()
    if (fileInfo?.canHaveStableCopy() == true) {
        val target = File(fileFolder, fitFileName(fileInfo.name!!))
        if (activeReads.containsKey(target.canonicalFile)) {
            throw java.io.IOException("This cached book is still open. Try again after closing it.")
        }
        /* The old copy stops being valid until the new one is complete. */
        File(fileFolder, STAMP).delete()
        return target
    }
    val fullName = (fileInfo?.name ?: fileInfo?.file?.name ?: "test_book")
    val suffix = ".$extension"
    val noExtName = if (fullName.takeLast(suffix.length).lowercase(Locale.ROOT) == suffix.lowercase(Locale.ROOT)) {
        fullName.dropLast(suffix.length)
    } else {
        fullName
    }
    /* createTempFile appends up to 19 random digits before the suffix. */
    val prefix = fitFileName(noExtName, MAX_FILE_NAME_BYTES - ".$extension".utf8Size() - 19)
    return File.createTempFile(if (prefix.length < 3) "tmp$prefix" else prefix, ".$extension", fileFolder)
}

/** Scratch is outside the managed cache tree so trim cannot delete an in-flight copy. */
internal fun Context.createContentCopyStage(): File = File.createTempFile("orion-copy-", ".part", cacheDir)

/** Publish fully closed input, rather than truncating the cache path during provider I/O. */
@Synchronized
internal fun Context.publishContentCopy(
    stage: File,
    fileInfo: FileInfo?,
    extension: String,
    claimPublication: () -> Boolean,
): Pair<File, java.io.Closeable>? {
    // Claim under the cache monitor, before creating/replacing any managed file.
    // A claimed publication finishes in this monitor even if its UI owner retires.
    if (!claimPublication()) return null
    val stable = fileInfo?.canHaveStableCopy() == true
    val expectedLength = fileInfo?.size ?: 0L
    if (stable && expectedLength > 0 && stage.length() != expectedLength) {
        throw java.io.IOException("The copied document size did not match the source")
    }
    val target = createTmpFile(fileInfo, extension)
    if (!stage.renameTo(target)) {
        if (!stable) target.delete() // only the newly reserved empty path
        throw java.io.IOException("Couldn't publish the temporary copy")
    }
    onTmpCopyComplete(target, fileInfo)
    return target to checkNotNull(pinContentCopy(target))
}

/** Called on a worker thread once [copy] of [fileInfo] is complete: stamps it and trims the others. */
@Synchronized
internal fun Context.onTmpCopyComplete(copy: File, fileInfo: FileInfo?) {
    val folder = copy.parentFile
    if (fileInfo?.canHaveStableCopy() == true && folder == copyFolderFor(fileInfo)) {
        File(folder, STAMP).writeText(fileInfo.stamp())
    }
    trimContentCopies(keep = folder)
}

/**
 * Removes copies, least recently used first, until all of them take at most [limitBytes]. [keep]
 * (the copy just made, the book about to open) is never removed. A copy is a folder under an
 * authority; loose files and folders of older layouts are removed the same way.
 */
@Synchronized
internal fun Context.trimContentCopies(keep: File?, limitBytes: Long = CONTENT_COPIES_LIMIT_BYTES) {
    val entries = cacheContentFolder().listFiles().orEmpty().flatMap { authority ->
        if (authority.isDirectory) authority.listFiles().orEmpty().toList() else listOf(authority)
    }.map { it to it.walkBottomUp().filter { file -> file.isFile }.sumOf { file -> file.length() } }

    var total = entries.sumOf { it.second }
    for ((entry, size) in entries.sortedBy { lastUse(it.first) }) {
        if (total <= limitBytes) break
        if (entry == keep) continue
        val canonical = entry.canonicalFile
        if (activeReads.keys.any { it == canonical || it.isUnder(canonical) }) continue
        log("Removing a cached copy: " + (size shr 10) + " KB, " + (total shr 20) + " MB in copies")
        if (entry.deleteRecursively()) total -= size
    }
}

private fun lastUse(entry: File): Long {
    File(entry, STAMP).takeIf { it.exists() }?.let { return it.lastModified() }
    return entry.walkBottomUp().maxOfOrNull { it.lastModified() } ?: 0
}
