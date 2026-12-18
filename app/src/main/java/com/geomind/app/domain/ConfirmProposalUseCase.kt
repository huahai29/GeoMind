package com.geomind.app.domain

import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskWriteReceipt
import com.geomind.app.data.entity.UserFeedbackAction
import com.geomind.app.engine.CancelledSessionRestore
import com.geomind.app.engine.isRestorationNotice
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.engine.TaskUpdateResult
import com.geomind.app.engine.matchesImport
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationInbox

internal data class Confirmation(
    val message: String?,
    val keep: Boolean = false,
    val replacement: ParsedProposalItem? = null,
    val update: TaskUpdateResult? = null,
    val newTask: TaskEntity? = null
)

/** Caller holds the shared write lock. Consume the source and persist the revision atomically. */
internal class ConfirmProposalUseCase @javax.inject.Inject constructor(
    private val db: GeoMindDatabase,
    private val repository: TaskRepository,
    private val localParser: LocalTaskParser
) {
    private val taskDao = db.taskDao()
    private val placeDao = db.placeDao()
    private val logDao = db.captureLogDao()
    private val receiptDao = db.taskWriteReceiptDao()
    private val inbox = db.notificationInboxDao()
    private val shareImports = db.shareImportDao()

    suspend operator fun invoke(
        proposal: ParsedProposalItem,
        chosenRemindAtMillis: Long?,
        hasExplicitRemindChoice: Boolean,
        selectedPlaceId: Long?
    ): Confirmation {
        var newTask: TaskEntity? = null
        var update: TaskUpdateResult? = null
        var replacement: ParsedProposalItem? = null
        var needsPlaceSelection = false
        if ((hasExplicitRemindChoice || proposal.action == ProposalAction.CREATE) &&
            chosenRemindAtMillis != null && chosenRemindAtMillis <= System.currentTimeMillis()) {
            return Confirmation("闹钟已过期，请重新选择或关闭闹钟", keep = true)
        }
        val message = db.withTransaction {
            if (proposal.sourceType == SourceType.NOTIFICATION && !canDecideNotification(proposal)) {
                return@withTransaction "通知待确认项已清理或通知使用权已关闭"
            }
            if (receiptDao.get(proposal.operationId) != null) {
                inbox.consume(proposal.operationId)
                if (proposal.importSessionId != null) shareImports.consume(proposal.operationId)
                return@withTransaction "该提议已经确认"
            }
            val allPlaces = placeDao.getAllPlaces()
            val candidates = TaskUpdateEngine.placeCandidates(proposal.patch.placeKeyword, allPlaces)
            val selectedPlace = candidates.firstOrNull { it.id == selectedPlaceId }
            if ((candidates.size > 1 || selectedPlaceId != null) && selectedPlace == null) {
                needsPlaceSelection = true
                return@withTransaction "地点已变化或有多个同名地点，请重新选择"
            }
            val now = System.currentTimeMillis()
            val text = when (proposal.action) {
                ProposalAction.CREATE -> {
                    val active = taskDao.getProposalTasks()
                    if (active.any { it.matchesImport(proposal) }) {
                        "该事项已存在，已保留原事项"
                    } else {
                        val checked = localParser.recheckCampusCreation(proposal, active, placeDao.getAllPlaces())
                        if (checked != null) {
                            replacement = checked
                            return@withTransaction "清单中已有对应事项，请核对提议"
                        }
                        newTask = insertProposedTask(proposal, chosenRemindAtMillis, now, selectedPlace ?: candidates.singleOrNull())
                        "已确认新建：${newTask?.title}"
                    }
                }
                ProposalAction.NEEDS_REVIEW -> if (!proposal.isRestorationNotice) {
                    "未修改事项，请按原文核对"
                } else {
                    val latest = proposal.targetTask?.let { taskDao.getById(it.id) }
                    val reopened = latest?.let { CancelledSessionRestore.apply(proposal, it, now, chosenRemindAtMillis.takeIf { hasExplicitRemindChoice }) }
                    if (latest == null || reopened == null) {
                        replacement = proposal.copy(targetTask = null, candidates = emptyList(), changeSummary = CancelledSessionRestore.MANUAL)
                        return@withTransaction "原事项已变化或不能安全恢复，请手动核对"
                    }
                    repository.writeTaskRevision(latest, reopened, proposal.evidenceQuote, proposal.sourceApp, proposal.operationId)
                    update = reopened
                    reopened.changeSummary
                }
                ProposalAction.CANCEL, ProposalAction.UPDATE -> {
                    val latest = proposal.targetTask?.let { taskDao.getById(it.id) }
                    when {
                        latest == null || latest.isCompleted -> "目标事项已删除或完成，已移除此提议"
                        else -> {
                            val reviewed = TaskUpdateEngine.reviewProposal(proposal, latest)
                            if (reviewed !== proposal) {
                                replacement = reviewed
                                return@withTransaction if (reviewed.action == ProposalAction.STALE_SOURCE) {
                                    "消息早于已确认的安排"
                                } else {
                                    "事项已变化，请核对新的差异后再确认"
                                }
                            }
                            val result = TaskUpdateEngine.applyProposalUpdate(
                                old = latest,
                                proposal = proposal,
                                knownPlaces = allPlaces,
                                nowMillis = now,
                                overrideRemindAtMillis = chosenRemindAtMillis,
                                useOverrideRemindAt = hasExplicitRemindChoice,
                                selectedPlace = selectedPlace
                            )
                            repository.writeTaskRevision(latest, result, proposal.evidenceQuote, proposal.sourceApp, proposal.operationId)
                            update = result
                            if (proposal.action == ProposalAction.CANCEL) "已取消事项和提醒" else "已更新至 v${result.updatedTask.version}"
                        }
                    }
                }
                ProposalAction.DUPLICATE -> "已保留原事项"
                ProposalAction.STALE_SOURCE -> "已拦截过时消息，保留已确认的安排"
                ProposalAction.IGNORE -> null
            }
            logDao.insert(
                CaptureLogEntity(
                    sourcePkg = proposal.notificationPackage ?: proposal.sourceType.name,
                    maskedSnippet = "",
                    routeLayer = proposal.routeLayer,
                    userAction = UserFeedbackAction.ACCEPTED
                )
            )
            if (update == null) {
                receiptDao.insert(TaskWriteReceipt(proposal.operationId, newTask?.id, newTask?.version))
            }
            if (proposal.sourceType == SourceType.NOTIFICATION) {
                check(canDecideNotification(proposal))
                inbox.consume(proposal.operationId)
            }
            if (proposal.importSessionId != null) check(shareImports.consume(proposal.operationId) == 1)
            logDao.prune(now - NotificationInbox.RETENTION_MS)
            text
        }

        // 事务成功后才可作为下一条通知的上下文，回滚或重放不会产生候选。
        if (proposal.sourceType == SourceType.NOTIFICATION) {
            (newTask ?: update?.updatedTask)?.let { NotificationCaptureStore.rememberConfirmed(proposal, it) }
        }
        return Confirmation(message, needsPlaceSelection, replacement, update, newTask)
    }

    private suspend fun insertProposedTask(
        proposal: ParsedProposalItem, chosenRemindAtMillis: Long?, now: Long, place: PlaceEntity?
    ): TaskEntity {
        val task = TaskEntity(
            title = proposal.patch.title ?: "未命名事务",
            detail = TaskUpdateEngine.mergeDetail("", proposal.patch.detailReplace, proposal.patch.detailAppend),
            category = proposal.patch.category ?: TaskCategory.LIFE,
            sourceType = proposal.sourceType,
            sourceApp = proposal.sourceApp,
            sourceQuote = proposal.evidenceQuote,
            sourceTimestampMillis = proposal.sourceTimestampMillis ?: TaskEntity.UNKNOWN_SOURCE_TIMESTAMP,
            deadlineMillis = proposal.patch.deadlineMillis,
            remindAtMillis = chosenRemindAtMillis?.takeIf { it > now },
            alarmRequestCode = TaskUpdateEngine.nextAlarmRequestCode(0, proposal.evidenceQuote.hashCode().toLong(), 1, now),
            placeId = place?.id,
            placeKeyword = place?.name ?: proposal.patch.placeKeyword
        )
        return task.copy(id = db.insertTaskWithReminder(task))
    }

    private suspend fun canDecideNotification(proposal: ParsedProposalItem): Boolean =
        NotificationCaptureStore.hasSystemAccess.value &&
            NotificationCaptureStore.config.value.allowsProposal(proposal) &&
            inbox.containsPending(proposal.operationId)

    suspend fun dismiss(proposal: ParsedProposalItem) {
        db.withTransaction {
            if (proposal.sourceType == SourceType.NOTIFICATION) {
                if (!canDecideNotification(proposal)) return@withTransaction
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
    }
}
