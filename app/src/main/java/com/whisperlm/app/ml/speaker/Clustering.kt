package com.whisperlm.app.ml.speaker

/**
 * Groups voice prints so that each group is one person, without being told how
 * many there are: the two most similar groups are joined again and again until
 * no two groups are similar enough (average linkage on cosine similarity).
 */
internal object Clustering {

    /** Returns a group number for every vector. The vectors must have length one. */
    fun group(vectors: List<FloatArray>, minSimilarity: Float): IntArray {
        val n = vectors.size
        // The average similarity of two groups is the product of their mean vectors,
        // so a sum and a count per group are all that has to be kept.
        val sums = Array(n) { vectors[it].copyOf() }
        val counts = IntArray(n) { 1 }
        val alive = BooleanArray(n) { true }
        val parent = IntArray(n) { it }

        // Nearest-neighbour chain: follow the closest group until two choose each other.
        val chain = IntArray(n)
        var length = 0
        var next = 0
        var groups = n
        while (groups > 1) {
            if (length == 0) {
                while (!alive[next]) next++
                chain[length++] = next
            }
            val a = chain[length - 1]
            val previous = if (length > 1) chain[length - 2] else -1
            var best = previous
            var bestSimilarity = if (previous >= 0) dot(sums[a], sums[previous]) / counts[a] / counts[previous] else Float.NEGATIVE_INFINITY
            for (b in 0 until n) {
                if (b == a || b == previous || !alive[b]) continue
                val s = dot(sums[a], sums[b]) / counts[a] / counts[b]
                if (s > bestSimilarity) {
                    bestSimilarity = s
                    best = b
                }
            }
            if (best != previous) {
                chain[length++] = best
                continue
            }
            length -= 2
            for (i in sums[a].indices) sums[a][i] += sums[best][i]
            counts[a] += counts[best]
            alive[best] = false
            groups--
            // Later joins can only be weaker, so a join below the limit is simply not recorded.
            if (bestSimilarity >= minSimilarity) parent[root(parent, best)] = root(parent, a)
        }

        val numbers = HashMap<Int, Int>()
        return IntArray(n) { numbers.getOrPut(root(parent, it)) { numbers.size } }
    }

    private fun root(parent: IntArray, i: Int): Int {
        var r = i
        while (parent[r] != r) r = parent[r]
        return r
    }

    /**
     * Gives every voice in a window a different group, so that the total similarity
     * is as high as possible. Voices that are left over get their most similar group.
     */
    fun assign(similarity: List<FloatArray>): IntArray {
        val rows = similarity.size
        val groups = similarity.first().size
        val best = IntArray(rows) { row -> similarity[row].indices.maxBy { similarity[row][it] } }
        if (rows == 1 || groups == 1) return best
        val current = IntArray(rows) { -1 }
        val used = BooleanArray(groups)
        var bestTotal = Float.NEGATIVE_INFINITY
        fun search(row: Int, total: Float, skips: Int) {
            if (row == rows) {
                if (total > bestTotal) {
                    bestTotal = total
                    for (i in 0 until rows) best[i] = if (current[i] >= 0) current[i] else similarity[i].indices.maxBy { similarity[i][it] }
                }
                return
            }
            for (g in 0 until groups) {
                if (used[g]) continue
                used[g] = true
                current[row] = g
                search(row + 1, total + similarity[row][g], skips)
                used[g] = false
            }
            if (skips > 0) {
                current[row] = -1
                search(row + 1, total, skips - 1)
            }
        }
        search(0, 0f, maxOf(0, rows - groups))
        return best
    }
}
