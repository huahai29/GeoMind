package com.geomind.app.viewmodel

import com.geomind.app.engine.completionConflict
import com.geomind.app.performance.Diagnostics
import com.geomind.app.performance.Metric
import com.geomind.app.performance.Outcome
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.domain.ConfirmProposalUseCase
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.PatchField
import com.geomind.app.engine.keepingOriginal
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.canCreateDelivery
import com.geomind.app.engine.withReviewedDeadline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

@dagger.hilt.android.lifecycle.HiltViewModel
internal class ProposalViewModel @javax.inject.Inject constructor(
    private val session: ActivitySession,
    private val localParser: LocalTaskParser,
    private val confirm: ConfirmProposalUseCase
) : AndroidViewModel(session.application) {
    private val taskWrites = session.taskWrites
    private val places = session.places
    private val _toastMessage = session._toastMessage
    private val _pendingProposals = session._pendingProposals
    val pendingProposals: StateFlow<List<ParsedProposalItem>> = _pendingProposals.asStateFlow()
    private val _isConfirming = MutableStateFlow(false)
    val isConfirming = _isConfirming.asStateFlow()
    fun selectCandidate(item: ParsedProposalItem, task: TaskEntity) {
        if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== item) return
        val selected = localParser.selectCandidate(item, task, places.value)
        _pendingProposals.value = listOf(selected) + _pendingProposals.value.drop(1)
    }

    fun selectProposalDeadline(item: ParsedProposalItem, deadline: Long) {
        if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== item || !item.canChooseDeadline) return
        _pendingProposals.value = listOf(item.withReviewedDeadline(deadline)) + _pendingProposals.value.drop(1)
    }

    fun createDeliveryFromProposal(item: ParsedProposalItem) {
        if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== item || !item.canCreateDelivery) return
        val creation = item.copy(action = ProposalAction.CREATE, candidates = emptyList(), changeSummary = null)
        _pendingProposals.value = listOf(creation) + _pendingProposals.value.drop(1)
    }

    fun confirmProposal(
        proposal: ParsedProposalItem,
        chosenRemindAtMillis: Long? = null,
        hasExplicitRemindChoice: Boolean = false,
        selectedPlaceId: Long? = null,
        keepOriginal: Set<PatchField> = emptySet(),
        onSaved: (Long?) -> Unit
    ) {
        viewModelScope.launch {
            if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== proposal) return@launch
            _isConfirming.value = true
            try {
                val saved = taskWrites.withLock {
                    if (_pendingProposals.value.firstOrNull() !== proposal) return@withLock null
                    Diagnostics.measure(Metric.CONFIRM, { if (it == null) Outcome.EMPTY else Outcome.OK }) {
                        saveProposal(proposal, chosenRemindAtMillis, hasExplicitRemindChoice, selectedPlaceId, keepOriginal)
                    }
                }
                if (saved != null) {
                    if (proposal.routeLayer == com.geomind.app.engine.ConversationCompletion.LAYER)
                        Diagnostics.record(Metric.COMPLETION)
                    if (proposal.completionConflict) Diagnostics.record(Metric.CONFLICT)
                    onSaved(saved.remindAtMillis)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = "保存提议时出错，请核对事项与提醒状态"
            } finally {
                _isConfirming.value = false
            }
        }
    }

    private suspend fun saveProposal(
        proposal: ParsedProposalItem,
        chosenRemindAtMillis: Long?,
        hasExplicitRemindChoice: Boolean,
        selectedPlaceId: Long?,
        keepOriginal: Set<PatchField>
    ): TaskEntity? {
        val reviewed = proposal.keepingOriginal(keepOriginal)
        val (message, keep, replacement, update, newTask) = confirm(
            reviewed, chosenRemindAtMillis, hasExplicitRemindChoice, selectedPlaceId.takeUnless { PatchField.PLACE in keepOriginal }
        )
        if (keep) {
            _toastMessage.value = message
            return null
        }
        // 先消费已提交的提议，避免调度出错后重试时重复写入。
        _pendingProposals.value = _pendingProposals.value.flatMap {
            if (it === proposal) listOfNotNull(replacement) else listOf(it)
        }
        _toastMessage.value = message
        update?.let { session.syncTaskReminder(it) }
        if (newTask?.remindAtMillis != null) session.reconcileTaskReminders()
        return update?.updatedTask ?: newTask
    }

    fun dismissProposal(proposal: ParsedProposalItem) {
        viewModelScope.launch {
            taskWrites.withLock {
                if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== proposal) return@withLock
                confirm.dismiss(proposal)
                Diagnostics.record(Metric.DISMISS)
                _pendingProposals.value = _pendingProposals.value.filterNot { it === proposal }
            }
        }
    }
}
