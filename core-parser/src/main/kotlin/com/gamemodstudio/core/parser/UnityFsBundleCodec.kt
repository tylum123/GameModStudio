package com.gamemodstudio.core.parser

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class UnityFsBlock(
    val uncompressedSize: Int,
    val compressedSize: Int,
    val flags: Int,
    val uncompressedOffset: Long,
    val compressedOffset: Long
) {
    val compressionType: Int get() = flags and 0x3F
}

data class UnityFsNode(
    val offset: Long,
    val size: Long,
    val flags: Int,
    val name: String
) {
    val isSerializedFile: Boolean
        get() = (flags and 0x04) != 0 &&
            !name.endsWith(".resS", ignoreCase = true) &&
            !name.endsWith(".resource", ignoreCase = true)
}

data class UnityFsBundleHeader(
    val version: Int,
    val unityVersion: String,
    val unityRevision: String,
    val fileSize: Long,
    val flags: Int,
    val hash16: ByteArray,
    val blocksDataStart: Long,
    val blocks: List<UnityFsBlock>,
    val nodes: List<UnityFsNode>
)

/**
 * Pure-Kotlin, low-RAM random-access reader and streaming block-level patcher for Unity `UnityFS`
 * bundles (`data.unity3d`, Addressables `*.bundle`) across Unity 2019–Unity 6 (`version 6..8`).
 *
 * Only decompresses the LZ4/LZ4HC blocks overlapping the requested SerializedFile node
 * (skipping multi-hundred-MB `.resS` texture/audio blobs), and when patching streams all
 * untouched blocks verbatim without decompressing them.
 */
object UnityFsBundleCodec {

    private const val SIGNATURE = "UnityFS"
    private const val COMP_NONE = 0
    private const val COMP_LZ4 = 2
    private const val COMP_LZ4HC = 3
    private const val FLAG_BLOCKS_INFO_AT_END = 0x80
    private const val FLAG_BLOCK_INFO_NEED_PADDING_AT_START = 0x200
    private const val CHUNK_SIZE = 131_072 // Standard 128 KB UnityFS block size

    fun inspectBundle(bundleFile: File): UnityFsBundleHeader? {
        if (!bundleFile.isFile || bundleFile.length() < 64L) return null
        return runCatching {
            RandomAccessFile(bundleFile, "r").use { raf ->
                val headLen = minOf(bundleFile.length(), 4096L).toInt()
                val head = ByteArray(headLen)
                raf.readFully(head)

                var p = 0
                val sigEnd = indexOfZero(head, p) ?: return null
                val sig = String(head, p, sigEnd - p, Charsets.UTF_8)
                if (sig != SIGNATURE) return null
                p = sigEnd + 1

                val be = ByteBuffer.wrap(head).order(ByteOrder.BIG_ENDIAN)
                if (p + 4 > head.size) return null
                val version = be.getInt(p)
                if (version !in 6..8) return null
                p += 4

                val uVerEnd = indexOfZero(head, p) ?: return null
                val unityVersion = String(head, p, uVerEnd - p, Charsets.UTF_8)
                p = uVerEnd + 1

                val uRevEnd = indexOfZero(head, p) ?: return null
                val unityRevision = String(head, p, uRevEnd - p, Charsets.UTF_8)
                p = uRevEnd + 1

                if (p + 20 > head.size) return null
                val fileSize = be.getLong(p); p += 8
                val compInfoSize = be.getInt(p); p += 4
                val uncompInfoSize = be.getInt(p); p += 4
                val flags = be.getInt(p); p += 4

                if (compInfoSize <= 0 || uncompInfoSize <= 0 ||
                    compInfoSize > 32 * 1024 * 1024 || uncompInfoSize > 64 * 1024 * 1024
                ) {
                    return null
                }

                if (version >= 7) {
                    p = align16(p)
                }

                val infoAtEnd = (flags and FLAG_BLOCKS_INFO_AT_END) != 0
                val infoCompType = flags and 0x3F
                val infoOffset: Long
                var blocksDataStart: Long

                if (infoAtEnd) {
                    infoOffset = bundleFile.length() - compInfoSize.toLong()
                    blocksDataStart = p.toLong()
                } else {
                    infoOffset = p.toLong()
                    blocksDataStart = p.toLong() + compInfoSize.toLong()
                }
                if ((flags and FLAG_BLOCK_INFO_NEED_PADDING_AT_START) != 0) {
                    blocksDataStart = align16Long(blocksDataStart)
                }
                if (infoOffset < 0 || infoOffset + compInfoSize > bundleFile.length()) return null

                val compInfo = ByteArray(compInfoSize)
                raf.seek(infoOffset)
                raf.readFully(compInfo)

                val infoBytes = when (infoCompType) {
                    COMP_NONE -> compInfo
                    COMP_LZ4, COMP_LZ4HC -> lz4Decompress(compInfo, 0, compInfo.size, uncompInfoSize) ?: return null
                    else -> return null
                }
                if (infoBytes.size < 24) return null

                val hash16 = infoBytes.copyOfRange(0, 16)
                val infoBuf = ByteBuffer.wrap(infoBytes).order(ByteOrder.BIG_ENDIAN)
                var ip = 16

                val blockCount = infoBuf.getInt(ip); ip += 4
                if (blockCount < 0 || blockCount > 2_000_000 || ip + blockCount * 10 > infoBytes.size) return null

                val blocks = ArrayList<UnityFsBlock>(blockCount)
                var uOff = 0L
                var cOff = blocksDataStart
                for (i in 0 until blockCount) {
                    val uSize = infoBuf.getInt(ip)
                    val cSize = infoBuf.getInt(ip + 4)
                    val bFlags = infoBuf.getShort(ip + 8).toInt() and 0xFFFF
                    ip += 10
                    if (uSize < 0 || cSize < 0) return null
                    blocks += UnityFsBlock(
                        uncompressedSize = uSize,
                        compressedSize = cSize,
                        flags = bFlags,
                        uncompressedOffset = uOff,
                        compressedOffset = cOff
                    )
                    uOff += uSize.toLong()
                    cOff += cSize.toLong()
                }

                if (ip + 4 > infoBytes.size) return null
                val nodeCount = infoBuf.getInt(ip); ip += 4
                if (nodeCount < 0 || nodeCount > 100_000) return null

                val nodes = ArrayList<UnityFsNode>(nodeCount)
                for (i in 0 until nodeCount) {
                    if (ip + 20 > infoBytes.size) return null
                    val nOff = infoBuf.getLong(ip); ip += 8
                    val nSz = infoBuf.getLong(ip); ip += 8
                    val nFlags = infoBuf.getInt(ip); ip += 4
                    val nEnd = indexOfZero(infoBytes, ip) ?: return null
                    val nName = String(infoBytes, ip, nEnd - ip, Charsets.UTF_8)
                    ip = nEnd + 1
                    nodes += UnityFsNode(offset = nOff, size = nSz, flags = nFlags, name = nName)
                }

                UnityFsBundleHeader(
                    version = version,
                    unityVersion = unityVersion,
                    unityRevision = unityRevision,
                    fileSize = fileSize,
                    flags = flags,
                    hash16 = hash16,
                    blocksDataStart = blocksDataStart,
                    blocks = blocks,
                    nodes = nodes
                )
            }
        }.getOrNull()
    }

    /**
     * Reads ONLY the uncompressed byte slice for [node] by decompressing the exact overlapping blocks.
     */
    fun readNodeBytes(
        bundleFile: File,
        header: UnityFsBundleHeader,
        node: UnityFsNode,
        maxSizeBytes: Long = 32L * 1024L * 1024L
    ): ByteArray? {
        if (node.size <= 0L || node.size > maxSizeBytes) return null
        val nodeStart = node.offset
        val nodeEnd = node.offset + node.size
        val out = ByteArray(node.size.toInt())

        return runCatching {
            RandomAccessFile(bundleFile, "r").use { raf ->
                for (block in header.blocks) {
                    val bStart = block.uncompressedOffset
                    val bEnd = bStart + block.uncompressedSize.toLong()
                    if (bEnd <= nodeStart) continue
                    if (bStart >= nodeEnd) break

                    val rawBlock = readAndDecompressBlock(raf, block) ?: return null
                    val copyStart = maxOf(nodeStart, bStart)
                    val copyEnd = minOf(nodeEnd, bEnd)
                    val len = (copyEnd - copyStart).toInt()
                    val srcOffset = (copyStart - bStart).toInt()
                    val dstOffset = (copyStart - nodeStart).toInt()
                    System.arraycopy(rawBlock, srcOffset, out, dstOffset, len)
                }
                out
            }
        }.getOrNull()
    }

    /**
     * Streaming block-level patcher: replaces one or more SerializedFile nodes inside [bundleFile]
     * while streaming every untouched block's raw compressed bytes verbatim (zero RAM overhead for `.resS`).
     */
    fun patchBundleNodes(
        bundleFile: File,
        patchedNodesByName: Map<String, ByteArray>
    ): Boolean {
        if (patchedNodesByName.isEmpty()) return false
        val header = inspectBundle(bundleFile) ?: return false

        // Resolve non-overlapping target nodes sorted by offset
        val targetNodes = header.nodes
            .filter { it.name in patchedNodesByName }
            .sortedBy { it.offset }
        if (targetNodes.isEmpty()) return false

        // Map each target node to the minimal contiguous block range [firstIdx..lastIdx]
        data class PatchSpan(
            val firstBlockIdx: Int,
            val lastBlockIdx: Int,
            val nodes: MutableList<UnityFsNode>
        )

        val spans = mutableListOf<PatchSpan>()
        for (node in targetNodes) {
            val nStart = node.offset
            val nEnd = node.offset + node.size
            val firstIdx = header.blocks.indexOfFirst { it.uncompressedOffset + it.uncompressedSize > nStart }
            val lastIdx = header.blocks.indexOfLast { it.uncompressedOffset < nEnd }
            if (firstIdx < 0 || lastIdx < firstIdx) return false

            val prev = spans.lastOrNull()
            if (prev != null && firstIdx <= prev.lastBlockIdx) {
                spans[spans.lastIndex] = prev.copy(
                    lastBlockIdx = maxOf(prev.lastBlockIdx, lastIdx),
                    nodes = (prev.nodes + node).toMutableList()
                )
            } else {
                spans += PatchSpan(firstIdx, lastIdx, mutableListOf(node))
            }
        }

        // Compute new directory node offsets & sizes
        val newNodes = ArrayList<UnityFsNode>(header.nodes.size)
        val sortedOrigNodes = header.nodes.withIndex().sortedBy { it.value.offset }
        val deltaByIndex = LongArray(header.nodes.size)
        val newSizeByIndex = LongArray(header.nodes.size) { header.nodes[it].size }
        var cumulativeDelta = 0L
        for ((origIdx, node) in sortedOrigNodes) {
            deltaByIndex[origIdx] = cumulativeDelta
            val replacement = patchedNodesByName[node.name]
            if (replacement != null) {
                newSizeByIndex[origIdx] = replacement.size.toLong()
                cumulativeDelta += replacement.size.toLong() - node.size
            }
        }
        for (i in header.nodes.indices) {
            val n = header.nodes[i]
            newNodes += n.copy(
                offset = n.offset + deltaByIndex[i],
                size = newSizeByIndex[i]
            )
        }

        // Pre-build patched uncompressed payload chunks for each modified span
        val spanNewBlocks = HashMap<Int, List<ByteArray>>(spans.size)
        RandomAccessFile(bundleFile, "r").use { raf ->
            for (span in spans) {
                val spanStartOff = header.blocks[span.firstBlockIdx].uncompressedOffset
                val spanOut = ByteArrayOutputStream()
                for (bi in span.firstBlockIdx..span.lastBlockIdx) {
                    val decomp = readAndDecompressBlock(raf, header.blocks[bi]) ?: return false
                    spanOut.write(decomp)
                }
                val origSpanBytes = spanOut.toByteArray()

                // Rebuild span bytes by splicing each modified node inside this span
                val rebuilt = ByteArrayOutputStream(origSpanBytes.size + 4096)
                var cursor = 0
                for (node in span.nodes.sortedBy { it.offset }) {
                    val relStart = (node.offset - spanStartOff).toInt()
                    val relEnd = relStart + node.size.toInt()
                    if (relStart < cursor || relEnd > origSpanBytes.size) return false
                    if (relStart > cursor) {
                        rebuilt.write(origSpanBytes, cursor, relStart - cursor)
                    }
                    rebuilt.write(patchedNodesByName.getValue(node.name))
                    cursor = relEnd
                }
                if (cursor < origSpanBytes.size) {
                    rebuilt.write(origSpanBytes, cursor, origSpanBytes.size - cursor)
                }
                val rebuiltBytes = rebuilt.toByteArray()

                val chunks = mutableListOf<ByteArray>()
                var pos = 0
                while (pos < rebuiltBytes.size) {
                    val end = minOf(pos + CHUNK_SIZE, rebuiltBytes.size)
                    chunks += rebuiltBytes.copyOfRange(pos, end)
                    pos = end
                }
                spanNewBlocks[span.firstBlockIdx] = chunks
            }
        }

        // Build final block metadata list
        val spanByStart = spans.associateBy { it.firstBlockIdx }
        data class BlockWritePlan(
            val uncompressedSize: Int,
            val compressedSize: Int,
            val flags: Int,
            val rawPayload: ByteArray?,       // Non-null for patched uncompressed chunks
            val origCompressedOffset: Long    // Used when rawPayload == null to stream from source
        )

        val writePlans = ArrayList<BlockWritePlan>(header.blocks.size + 32)
        var bi = 0
        while (bi < header.blocks.size) {
            val span = spanByStart[bi]
            if (span != null) {
                for (chunk in spanNewBlocks.getValue(bi)) {
                    writePlans += BlockWritePlan(
                        uncompressedSize = chunk.size,
                        compressedSize = chunk.size,
                        flags = COMP_NONE,
                        rawPayload = chunk,
                        origCompressedOffset = -1L
                    )
                }
                bi = span.lastBlockIdx + 1
            } else {
                val orig = header.blocks[bi]
                writePlans += BlockWritePlan(
                    uncompressedSize = orig.uncompressedSize,
                    compressedSize = orig.compressedSize,
                    flags = orig.flags,
                    rawPayload = null,
                    origCompressedOffset = orig.compressedOffset
                )
                bi++
            }
        }

        // Serialize uncompressed blocksAndDirectoryInfo
        val infoStream = ByteArrayOutputStream(20 + writePlans.size * 10 + newNodes.size * 48)
        infoStream.write(header.hash16)
        writeIntBE(infoStream, writePlans.size)
        for (plan in writePlans) {
            writeIntBE(infoStream, plan.uncompressedSize)
            writeIntBE(infoStream, plan.compressedSize)
            writeShortBE(infoStream, plan.flags)
        }
        writeIntBE(infoStream, newNodes.size)
        for (node in newNodes) {
            writeLongBE(infoStream, node.offset)
            writeLongBE(infoStream, node.size)
            writeIntBE(infoStream, node.flags)
            infoStream.write(node.name.toByteArray(Charsets.UTF_8))
            infoStream.write(0)
        }
        val infoBytes = infoStream.toByteArray()

        // Clear compression bits & infoAtEnd so header+info sit cleanly at start with exact size
        val newFlags = (header.flags and 0x3F.inv() and FLAG_BLOCKS_INFO_AT_END.inv()) or 0x40
        val headPrefixStream = ByteArrayOutputStream(128)
        headPrefixStream.write(SIGNATURE.toByteArray(Charsets.UTF_8))
        headPrefixStream.write(0)
        writeIntBE(headPrefixStream, header.version)
        headPrefixStream.write(header.unityVersion.toByteArray(Charsets.UTF_8))
        headPrefixStream.write(0)
        headPrefixStream.write(header.unityRevision.toByteArray(Charsets.UTF_8))
        headPrefixStream.write(0)
        val fileSizeFieldPos = headPrefixStream.size()
        writeLongBE(headPrefixStream, 0L) // placeholder for total fileSize
        writeIntBE(headPrefixStream, infoBytes.size)
        writeIntBE(headPrefixStream, infoBytes.size)
        writeIntBE(headPrefixStream, newFlags)
        if (header.version >= 7) {
            val pad = align16(headPrefixStream.size()) - headPrefixStream.size()
            repeat(pad) { headPrefixStream.write(0) }
        }
        val headPrefix = headPrefixStream.toByteArray()
        val afterInfoPos = headPrefix.size + infoBytes.size
        val dataPad = if ((newFlags and FLAG_BLOCK_INFO_NEED_PADDING_AT_START) != 0) {
            align16(afterInfoPos) - afterInfoPos
        } else {
            0
        }
        val totalBlocksBytes = writePlans.sumOf { it.compressedSize.toLong() }
        val finalFileSize = afterInfoPos.toLong() + dataPad.toLong() + totalBlocksBytes
        ByteBuffer.wrap(headPrefix).order(ByteOrder.BIG_ENDIAN).putLong(fileSizeFieldPos, finalFileSize)

        val tmpFile = File(bundleFile.parentFile, "${bundleFile.name}.gms_tmp")
        return runCatching {
            RandomAccessFile(bundleFile, "r").use { srcRaf ->
                BufferedOutputStream(FileOutputStream(tmpFile), 256 * 1024).use { out ->
                    out.write(headPrefix)
                    out.write(infoBytes)
                    repeat(dataPad) { out.write(0) }

                    val copyBuf = ByteArray(65536)
                    for (plan in writePlans) {
                        if (plan.rawPayload != null) {
                            out.write(plan.rawPayload)
                        } else {
                            srcRaf.seek(plan.origCompressedOffset)
                            var remaining = plan.compressedSize
                            while (remaining > 0) {
                                val toRead = minOf(remaining, copyBuf.size)
                                val read = srcRaf.read(copyBuf, 0, toRead)
                                if (read <= 0) error("Unexpected EOF streaming UnityFS block")
                                out.write(copyBuf, 0, read)
                                remaining -= read
                            }
                        }
                    }
                    out.flush()
                }
            }
            if (!bundleFile.delete() && bundleFile.exists()) {
                tmpFile.delete()
                return false
            }
            if (!tmpFile.renameTo(bundleFile)) {
                tmpFile.copyTo(bundleFile, overwrite = true)
                tmpFile.delete()
            }
            true
        }.getOrElse {
            tmpFile.delete()
            false
        }
    }

    private fun readAndDecompressBlock(raf: RandomAccessFile, block: UnityFsBlock): ByteArray? {
        val raw = ByteArray(block.compressedSize)
        raf.seek(block.compressedOffset)
        raf.readFully(raw)
        return when (block.compressionType) {
            COMP_NONE -> raw
            COMP_LZ4, COMP_LZ4HC -> lz4Decompress(raw, 0, raw.size, block.uncompressedSize)
            else -> null
        }
    }

    /**
     * Pure-Kotlin standard LZ4 block decompressor (handles both LZ4 and LZ4HC).
     */
    fun lz4Decompress(src: ByteArray, srcOff: Int, srcLen: Int, expectedOutLen: Int): ByteArray? {
        if (expectedOutLen < 0 || expectedOutLen > 64 * 1024 * 1024) return null
        val dst = ByteArray(expectedOutLen)
        var sp = srcOff
        val sEnd = srcOff + srcLen
        var dp = 0

        while (sp < sEnd && dp < expectedOutLen) {
            val token = src[sp++].toInt() and 0xFF
            var litLen = token ushr 4
            if (litLen == 15) {
                var add: Int
                do {
                    if (sp >= sEnd) return null
                    add = src[sp++].toInt() and 0xFF
                    litLen += add
                } while (add == 255)
            }
            if (sp + litLen > sEnd || dp + litLen > expectedOutLen) return null
            System.arraycopy(src, sp, dst, dp, litLen)
            sp += litLen
            dp += litLen
            if (dp >= expectedOutLen || sp >= sEnd) break

            if (sp + 2 > sEnd) return null
            val offset = (src[sp].toInt() and 0xFF) or ((src[sp + 1].toInt() and 0xFF) shl 8)
            sp += 2
            if (offset <= 0 || offset > dp) return null

            var matchLen = (token and 0x0F) + 4
            if (matchLen == 19) {
                var add: Int
                do {
                    if (sp >= sEnd) return null
                    add = src[sp++].toInt() and 0xFF
                    matchLen += add
                } while (add == 255)
            }
            if (dp + matchLen > expectedOutLen) return null
            var matchPos = dp - offset
            for (i in 0 until matchLen) {
                dst[dp++] = dst[matchPos++]
            }
        }
        return if (dp == expectedOutLen) dst else null
    }

    private fun indexOfZero(buf: ByteArray, start: Int): Int? {
        for (i in start until buf.size) {
            if (buf[i] == 0.toByte()) return i
        }
        return null
    }

    private fun align16(v: Int): Int = (v + 15) and 15.inv()
    private fun align16Long(v: Long): Long = (v + 15L) and 15L.inv()

    private fun writeShortBE(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeIntBE(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeLongBE(out: ByteArrayOutputStream, v: Long) {
        for (shift in 56 downTo 0 step 8) {
            out.write(((v ushr shift) and 0xFFL).toInt())
        }
    }
}
