package com.deniscerri.ytdl.database

/**
 * Local sorting for the home screen results (search results and playlists).
 *
 * Sorting is presentation only: it changes the ORDER BY of the results query
 * and never rewrites the stored rows, so [ResultSortType.RELEVANCE] always
 * restores the order the extractor returned the items in. There is no upload
 * date stored on a result, so date sorting is not offered.
 */
enum class ResultSortType {
    /** Original order returned by the extractor (insertion order). */
    RELEVANCE,
    TITLE,
    AUTHOR,
    DURATION
}

enum class ResultSortOrder {
    ASC, DESC
}

object ResultSorting {

    /**
     * Durations are stored as display strings ("2:00", "10:00", "1:02:03"),
     * as plain seconds, or empty/"LIVE"/"-1" when unknown, so they cannot be
     * ordered lexically. This expression converts them to seconds, or NULL
     * when the duration is unknown.
     */
    private val durationSeconds = """
        CASE
            WHEN duration IS NULL OR TRIM(duration) = '' OR TRIM(duration) GLOB '*[^0-9:]*' THEN NULL
            WHEN TRIM(duration) NOT LIKE '%:%' THEN CAST(TRIM(duration) AS INTEGER)
            WHEN LENGTH(TRIM(duration)) - LENGTH(REPLACE(TRIM(duration), ':', '')) >= 2 THEN
                CAST(SUBSTR(TRIM(duration), 1, INSTR(TRIM(duration), ':') - 1) AS INTEGER) * 3600
                + CAST(SUBSTR(SUBSTR(TRIM(duration), INSTR(TRIM(duration), ':') + 1), 1, INSTR(SUBSTR(TRIM(duration), INSTR(TRIM(duration), ':') + 1), ':') - 1) AS INTEGER) * 60
                + CAST(SUBSTR(SUBSTR(TRIM(duration), INSTR(TRIM(duration), ':') + 1), INSTR(SUBSTR(TRIM(duration), INSTR(TRIM(duration), ':') + 1), ':') + 1) AS INTEGER)
            ELSE
                CAST(SUBSTR(TRIM(duration), 1, INSTR(TRIM(duration), ':') - 1) AS INTEGER) * 60
                + CAST(SUBSTR(TRIM(duration), INSTR(TRIM(duration), ':') + 1) AS INTEGER)
        END
    """.trimIndent()

    fun orderByClause(type: ResultSortType, order: ResultSortOrder): String {
        val direction = order.name
        return when (type) {
            ResultSortType.RELEVANCE ->
                "creationTime $direction, id $direction"
            // Blank titles/authors and unknown durations always go last,
            // whichever direction is selected. Ties keep the original order.
            ResultSortType.TITLE ->
                "(title IS NULL OR TRIM(title) = '') ASC, title COLLATE NOCASE $direction, creationTime ASC, id ASC"
            ResultSortType.AUTHOR ->
                "(author IS NULL OR TRIM(author) = '') ASC, author COLLATE NOCASE $direction, creationTime ASC, id ASC"
            ResultSortType.DURATION ->
                "(($durationSeconds) IS NULL) ASC, ($durationSeconds) $direction, creationTime ASC, id ASC"
        }
    }

    /** Query for the paginated home results, filtered by playlist like before. */
    fun paginatedQuery(
        playlistTitle: String,
        type: ResultSortType,
        order: ResultSortOrder
    ): Pair<String, Array<Any>> = filteredQuery("*", playlistTitle, type, order)

    /** Same filter and order as [paginatedQuery], ids only. */
    fun idsQuery(
        playlistTitle: String,
        type: ResultSortType,
        order: ResultSortOrder
    ): Pair<String, Array<Any>> = filteredQuery("id", playlistTitle, type, order)

    private fun filteredQuery(
        columns: String,
        playlistTitle: String,
        type: ResultSortType,
        order: ResultSortOrder
    ): Pair<String, Array<Any>> {
        // `columns` only ever comes from the two callers above, never from user input.
        val sql = "SELECT $columns FROM results " +
            "WHERE playlistTitle LIKE '%' || ? || '%' " +
            "ORDER BY ${orderByClause(type, order)}"
        return sql to arrayOf(playlistTitle)
    }

    /**
     * Selecting a new sort type starts ascending (shortest/A-Z/original);
     * selecting the current one again flips the direction, like History.
     */
    fun nextSort(
        currentType: ResultSortType,
        currentOrder: ResultSortOrder,
        selected: ResultSortType
    ): Pair<ResultSortType, ResultSortOrder> {
        return if (selected != currentType) {
            selected to ResultSortOrder.ASC
        } else {
            selected to if (currentOrder == ResultSortOrder.ASC) {
                ResultSortOrder.DESC
            } else {
                ResultSortOrder.ASC
            }
        }
    }

    /** Ids displayed between two selected ids, in display order. */
    fun idsBetween(sortedIds: List<Long>, first: Long, second: Long): List<Long> {
        val firstIndex = sortedIds.indexOf(first)
        val secondIndex = sortedIds.indexOf(second)
        if (firstIndex == -1 || secondIndex == -1) return emptyList()
        val from = minOf(firstIndex, secondIndex)
        val to = maxOf(firstIndex, secondIndex)
        if (to - from < 2) return emptyList()
        return sortedIds.subList(from + 1, to)
    }
}
