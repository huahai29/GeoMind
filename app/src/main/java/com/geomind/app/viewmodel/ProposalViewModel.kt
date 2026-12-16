package com.geomind.app.viewmodel

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.UserFeedbackAction
import com.geomind.app.domain.ConfirmProposalUseCase
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.canCreateDelivery
import com.geomind.app.engine.withReviewedDeadline
import com.geomind.app.service.NotificationInbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

@dagger.hilt.android.lifecycle.HiltViewModel
internal class ProposalViewModel @javax.inject.Inject constructor(private val session: ActivitySession) : AndroidViewModel(session.application) {
    private val db = session.db
    private val repository = session.repository
    private val localParser = session.localParser
    private val taskWrites = session.taskWrites
    private val places = session.places
    private val _toastMessage = session._toastMessage
    private val _pendingProposals = session._pendingProposals
    private val logDao = db.captureLogDao()
    private val inbox = db.notificationInboxDao()
    private val shareImports = db.shareImportDao()
    private val confirm = ConfirmProposalUseCase(db, repository, localParser)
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
        onSaved: (Long?) -> Unit
    ) {
        viewModelScope.launch {
            if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== proposal) return@launch
            _isConfirming.value = true
            try {
                val saved = taskWrites.withLock {
                    if (_pendingProposals.value.firstOrNull() !== proposal) return@withLock null
                    saveProposal(proposal, chosenRemindAtMillis, hasExplicitRemindChoice, selectedPlaceId)
                }
                if (saved != null) onSaved(saved.remindAtMillis)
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
        selectedPlaceId: Long?
    ): TaskEntity? {
        val (message, keep, replacement, update, newTask) = confirm(proposal, chosenRemindAtMillis, hasExplicitRemindChoice, selectedPlaceId)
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
                db.withTransaction {
                    if (proposal.sourceType == SourceType.NOTIFICATION) {
                        if (!confirm.canDecideNotification(proposal)) return@withTransaction
                        inbox.consume(proposal.operationId)
                    }
                    if (proposal.importSessionId != null) shareImports.consume(proposal.operationId)
                    logDao.insert(CaptureLogEntity(
                        sourcePkg = proposal.notificationPackage ?: proposal.sourceType.name,
                        maskedSnippet = "",
                        routeLayer = proposal.routeLayer,
                        userAction = UserFeedbackAction.IGNORED
                    ))
                    logDao.prune(System.currentTimeMillis() - NotificationInbox.RETENTION_MS)
                }
                _pendingProposals.value = _pendingProposals.value.filterNot { it === proposal }
            }
        }
    }

}
