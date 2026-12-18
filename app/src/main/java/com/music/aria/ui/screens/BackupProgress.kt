package com.music.aria.ui.screens

internal enum class BackupItemState { WAITING, RUNNING, SUCCEEDED, FAILED }
internal enum class BackupOutcome { SUCCESS, FAILURE }

/** Count only selected components confirmed persisted, not work started or elapsed time. */
internal data class BackupProgress<T>(
    val items: Map<T, BackupItemState>,
    val finished: Boolean = false,
) {
    val successes: Int get() = items.values.count { it == BackupItemState.SUCCEEDED }
    val percent: Int get() = if (items.isEmpty()) 0 else successes * 100 / items.size

    val outcome: BackupOutcome?
        get() = when {
            !finished -> null
            items.isNotEmpty() && successes == items.size -> BackupOutcome.SUCCESS
            else -> BackupOutcome.FAILURE
        }

    fun started(item: T): BackupProgress<T> =
        if (!finished && items[item] == BackupItemState.WAITING) copy(items = items + (item to BackupItemState.RUNNING))
        else this

    fun completed(item: T, success: Boolean): BackupProgress<T> =
        if (!finished && (items[item] == BackupItemState.WAITING || items[item] == BackupItemState.RUNNING)) {
            val state = if (success) BackupItemState.SUCCEEDED else BackupItemState.FAILED
            copy(items = items + (item to state))
        } else this

    fun finish(): BackupProgress<T> = copy(items = items.mapValues { (_, state) ->
        if (state == BackupItemState.WAITING || state == BackupItemState.RUNNING) BackupItemState.FAILED
        else state
    }, finished = true)

    companion object {
        fun <T> selected(items: Collection<T>): BackupProgress<T> =
            BackupProgress(items.associateWith { BackupItemState.WAITING })
    }
}
