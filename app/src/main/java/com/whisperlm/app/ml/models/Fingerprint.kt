package com.whisperlm.app.ml.models

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest

/** What a look at every byte of a model file has shown: which of its [pieces] are [hurt], by their numbers. */
data class Condition(val pieces: Int, val hurt: List<Int>)

/** What to say about a file of which that many pieces are wrong, and what helps. */
fun damaged(hurt: Int, pieces: Int): String =
    "χάλασε στη λήψη: $hurt από τα $pieces κομμάτια του είναι λάθος. Κατέβασέ το ξανά και διάλεξε εδώ τη νέα λήψη, χωρίς να σβήσεις το μοντέλο: θα ενώσω τα σωστά κομμάτια των δύο."

/**
 * How a model file has to look: a mark for every piece of it. A download that went wrong often has the right size and
 * a wrong middle. Nothing else shows that: the model reads its file without complaint, and writes nonsense or nothing.
 * Piece by piece, because two downloads are seldom wrong at the same place, and then both together hold all of it.
 *
 * @param bytes the size of the whole file
 * @param marks the first eight bytes of the SHA-256 of each piece
 */
class Fingerprint(val name: String, val bytes: Long, private val marks: LongArray) {
    val pieces: Int get() = marks.size

    /** The mark of the first piece. That describes all that is in the file, so no other file begins with the same one. */
    val first: Long get() = marks[0]

    /** What to say of a file whose pieces have the marks [found]. Null when not one of them is right: then it is another file. */
    fun compare(found: List<Long>): Condition? =
        Condition(marks.size, marks.indices.filter { found.getOrNull(it) != marks[it] }).takeIf { it.hurt.size < marks.size }

    /** Puts a piece into [target] as it stands in [source], if it is right there. */
    fun mend(target: File, source: File, piece: Int): Boolean {
        val at = piece.toLong() * PIECE
        val bytes = ByteArray(minOf(bytes - at, PIECE.toLong()).toInt())
        if (source.length() < at + bytes.size) return false
        RandomAccessFile(source, "r").use { it.seek(at); it.readFully(bytes) }
        if (Marks().apply { add(bytes, bytes.size) }.all().single() != marks[piece]) return false
        RandomAccessFile(target, "rw").use { it.seek(at); it.write(bytes); it.fd.sync() }
        return true
    }

    companion object {
        const val PIECE = 1 shl 24

        /** One file in every line: its name, its size, and its marks without a gap. */
        fun read(text: String): List<Fingerprint> = text.lines().filter { it.isNotBlank() }.map { line ->
            val (name, bytes, marks) = line.split(' ')
            Fingerprint(name, bytes.toLong(), marks.chunked(16) { it.toString().toULong(16).toLong() }.toLongArray())
        }
    }
}

/** Counts the marks of a file while it is read, from its first byte to its last. */
class Marks {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val done = ArrayList<Long>()
    private var filled = 0

    /** That of the first piece, as soon as it is complete. */
    val first: Long? get() = done.firstOrNull()

    fun add(buffer: ByteArray, count: Int) {
        var at = 0
        while (at < count) {
            val n = minOf(count - at, Fingerprint.PIECE - filled)
            digest.update(buffer, at, n)
            at += n
            filled += n
            if (filled == Fingerprint.PIECE) close()
        }
    }

    /** The file ends here. */
    fun all(): List<Long> {
        if (filled > 0) close()
        return done
    }

    private fun close() {
        done += ByteBuffer.wrap(digest.digest()).long
        filled = 0
    }
}
