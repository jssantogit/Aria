package com.music.aria.ui.screens

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.music.aria.data.stats.BackupCenter
import com.music.aria.data.stats.BackupComponent
import com.music.aria.data.stats.PreparedBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class BackupOperation { CREATE, RESTORE }

internal data class BackupOperationState(
    val operation: BackupOperation? = null,
    val selectedMask: Int = 0,
    val document: PreparedBackup? = null,
    val readingDocument: Boolean = false,
    val invalidDocument: Boolean = false,
    val choosingTarget: Boolean = false,
    val progress: BackupProgress<BackupComponent>? = null,
    val restore: BackupCenter.RestoreSummary? = null,
) {
    val busy: Boolean get() = readingDocument || choosingTarget || progress?.finished == false
}

/** Holds the parsed backup and active transfer across configuration changes, not process death. */
internal class BackupOperationViewModel(app: Application) : AndroidViewModel(app) {
    private val mutable = MutableStateFlow(BackupOperationState())
    val state = mutable.asStateFlow()

    fun begin(operation: BackupOperation): Boolean {
        if (mutable.value.busy) return false
        mutable.value = BackupOperationState(
            operation = operation,
            selectedMask = if (operation == BackupOperation.CREATE) BackupComponent.allMask else 0,
        )
        return true
    }

    fun select(mask: Int) {
        val before = mutable.value
        if (before.busy || before.progress != null) return
        val allowed = if (before.operation == BackupOperation.CREATE) BackupComponent.allMask
        else before.document?.available.orEmpty().fold(0) { total, item -> total or item.bit }
        mutable.value = before.copy(selectedMask = mask and allowed)
    }

    fun prepare(uri: Uri?) {
        val before = mutable.value
        if (uri == null || before.operation != BackupOperation.RESTORE || before.busy || before.progress != null) return
        mutable.value = before.copy(document = null, selectedMask = 0, readingDocument = true, invalidDocument = false)
        viewModelScope.launch {
            try {
                val document = BackupCenter.prepare(getApplication(), uri).getOrNull()
                mutable.update {
                    it.copy(document = document, invalidDocument = document == null,
                        selectedMask = document?.available.orEmpty().fold(0) { mask, component -> mask or component.bit })
                }
            } finally {
                mutable.update { it.copy(readingDocument = false) }
            }
        }
    }

    fun chooseCreateTarget(): Boolean {
        val before = mutable.value
        if (before.operation != BackupOperation.CREATE || before.busy ||
            before.progress != null || BackupComponent.selection(before.selectedMask).isEmpty()) return false
        mutable.value = before.copy(choosingTarget = true)
        return true
    }

    fun create(uri: Uri?) {
        val before = mutable.value
        if (before.operation != BackupOperation.CREATE || !before.choosingTarget || before.progress != null) return
        mutable.value = before.copy(choosingTarget = false)
        if (uri == null) return
        val selected = BackupComponent.selection(before.selectedMask)
        runTransfer(selected) {
            BackupCenter.create(
                getApplication(), selected, uri,
                onComponentStarted = ::started, onComponentResult = ::completed,
            )
            null
        }
    }

    fun restore() {
        val before = mutable.value
        val document = before.document ?: return
        if (before.operation != BackupOperation.RESTORE || before.busy || before.progress != null) return
        val selected = BackupComponent.selection(before.selectedMask).intersect(document.available)
        runTransfer(selected) {
            BackupCenter.restore(
                getApplication(), document, selected,
                onComponentStarted = ::started, onComponentResult = ::completed,
            )
        }
    }

    fun finish(): Boolean {
        if (mutable.value.progress?.finished != true) return false
        mutable.value = BackupOperationState()
        return true
    }

    private fun started(component: BackupComponent) =
        mutable.update { it.copy(progress = it.progress?.started(component)) }

    private fun completed(component: BackupComponent, success: Boolean) =
        mutable.update { it.copy(progress = it.progress?.completed(component, success)) }

    private fun runTransfer(selected: Set<BackupComponent>, run: suspend () -> BackupCenter.RestoreSummary?) {
        if (selected.isEmpty() || mutable.value.progress != null) return
        mutable.update { it.copy(progress = BackupProgress.selected(selected)) }
        viewModelScope.launch {
            try {
                val result = run()
                mutable.update { it.copy(restore = result) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Report only confirmed stored components. Never expose imported text or URI errors.
            } finally {
                mutable.update { it.copy(progress = it.progress?.finish(), document = null) }
            }
        }
    }
}
