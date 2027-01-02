package com.agy.install

import android.system.ErrnoException
import android.system.Os
import com.agy.util.FileModeUtil
import com.agy.util.PathSafety
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/** Pure-Kotlin tar fallback with path-checked regular files, directories and symlinks. */
object TarExtractor {
    @JvmStatic
    @Throws(IOException::class)
    fun untarGz(raw: InputStream, dest: File): Int {
        GZIPInputStream(BufferedInputStream(raw, 1 shl 16), 1 shl 16).use { input ->
            return untar(input, dest)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun untar(input: InputStream, dest: File): Int {
        val header = ByteArray(512)
        var pendingName: String? = null
        var links = 0
        while (TarHeader.readBlock(input, header)) {
            if (TarHeader.isZeroBlock(header)) break
            var name = TarHeader.readField(header, 0, 100)
            val mode = TarHeader.readOctal(header, 100, 8)
            val size = TarHeader.readOctal(header, 124, 12)
            var type = header[156].toInt() and 0xff
            val link = TarHeader.readField(header, 157, 100)
            val dirPrefix = TarHeader.readField(header, 345, 155)
            if (type == 0) type = '0'.code
            if (type == 'L'.code) {
                pendingName = String(readEntry(input, size), StandardCharsets.UTF_8).trim()
                continue
            }
            if (type == 'K'.code || type == 'x'.code || type == 'g'.code) {
                skipEntry(input, size)
                continue
            }
            if (pendingName != null) {
                name = pendingName
                pendingName = null
            }
            if (dirPrefix.isNotEmpty()) name = "$dirPrefix/$name"
            val normalized = TarPath.normalize(name) ?: throw IOException("unsafe tar entry path")
            if (normalized.isEmpty()) {
                skipEntry(input, size)
                continue
            }
            val out = File(dest, normalized)
            ensureParentInside(dest, out)

            when (type) {
                '5'.code -> {
                    skipEntry(input, size)
                    removeConflictingLeaf(out, true)
                    if (!out.isDirectory && !out.mkdirs() && !out.isDirectory) {
                        throw IOException("cannot create dir $out")
                    }
                    FileModeUtil.applyMode(out, mode)
                }
                '0'.code -> {
                    removeConflictingLeaf(out, false)
                    writeFile(input, out, size, dest)
                    FileModeUtil.applyMode(out, mode)
                }
                '2'.code -> {
                    skipEntry(input, size)
                    validateLinkTarget(dest, out, link)
                    removeConflictingLeaf(out, false)
                    try {
                        Os.symlink(link, out.absolutePath)
                    } catch (e: ErrnoException) {
                        throw IOException("cannot create symlink $out -> $link", e)
                    }
                    links++
                }
                else -> {
                    skipEntry(input, size)
                    throw IOException("unsupported tar entry type ${type.toChar()} at $normalized")
                }
            }
        }
        return links
    }

    @Throws(IOException::class)
    private fun validateLinkTarget(dest: File, linkFile: File, target: String?) {
        if (target.isNullOrEmpty() || target.indexOf('\u0000') >= 0) {
            throw IOException("empty/invalid tar symlink target at $linkFile")
        }
        if (target.startsWith("/")) {
            val matcher = EnvPaths.TERMUX_ANY_PREFIX.matcher(target)
            if (!matcher.lookingAt()) {
                throw IOException("absolute tar symlink escapes env prefix: $target")
            }
            return
        }
        val resolved = File(linkFile.parentFile, target)
        if (!PathSafety.isInside(dest, resolved)) {
            throw IOException("tar symlink escapes env prefix: $linkFile -> $target")
        }
    }

    @Throws(IOException::class)
    private fun ensureParentInside(dest: File, out: File) {
        val parent = out.parentFile
        if (parent != null && !PathSafety.isInside(dest, parent)) {
            throw IOException("tar entry parent escapes env prefix: $out")
        }
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("cannot create parent $parent")
        }
    }

    @Throws(IOException::class)
    private fun removeConflictingLeaf(out: File, allowDirectory: Boolean) {
        if (TextFileDetector.isSymlink(out)) {
            try {
                Os.remove(out.absolutePath)
            } catch (e: ErrnoException) {
                throw IOException("cannot replace tar symlink $out", e)
            }
            return
        }
        if (!out.exists()) return
        if (out.isDirectory) {
            if (allowDirectory) return
            if (!out.delete()) throw IOException("cannot replace non-empty tar directory $out")
            return
        }
        if (!out.delete()) throw IOException("cannot replace tar file $out")
    }

    @Throws(IOException::class)
    private fun readEntry(input: InputStream, size: Long): ByteArray {
        if (size < 0 || size > (8L shl 20)) throw IOException("unreasonable tar entry size: $size")
        val out = ByteArrayOutputStream(size.toInt())
        copy(input, out, size)
        skipPadding(input, size)
        return out.toByteArray()
    }

    @Throws(IOException::class)
    private fun skipEntry(input: InputStream, size: Long) {
        skipExactly(input, size)
        skipPadding(input, size)
    }

    @Throws(IOException::class)
    private fun writeFile(input: InputStream, out: File, size: Long, dest: File) {
        ensureParentInside(dest, out)
        FileOutputStream(out).use { os -> copy(input, os, size) }
        skipPadding(input, size)
    }

    @Throws(IOException::class)
    private fun copy(input: InputStream, out: OutputStream, size: Long) {
        if (size < 0) throw IOException("negative tar entry size: $size")
        val buffer = ByteArray(64 * 1024)
        var remaining = size
        while (remaining > 0) {
            val read = input.read(buffer, 0, remaining.coerceAtMost(buffer.size.toLong()).toInt())
            if (read < 0) throw IOException("truncated tar entry")
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    @Throws(IOException::class)
    private fun skipExactly(input: InputStream, size: Long) {
        if (size <= 0) return
        var remaining = size
        val buffer = ByteArray(8192)
        while (remaining > 0) {
            val read = input.read(buffer, 0, remaining.coerceAtMost(buffer.size.toLong()).toInt())
            if (read < 0) throw IOException("truncated tar entry")
            remaining -= read
        }
    }

    @Throws(IOException::class)
    private fun skipPadding(input: InputStream, size: Long) {
        skipExactly(input, (512 - (size % 512)) % 512)
    }
}
