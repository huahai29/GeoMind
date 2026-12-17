package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import org.junit.Assert.*
import org.junit.Test

class ClassroomNumberTest {
    private val place = PlaceEntity(1, "学武楼101", "学武楼A101", 24.6, 118.3)
    private val variants = listOf("一零一", "一〇一", "一百零一", "１０１", " 101室", "101教室", " １０１ 室")

    @Test fun campusMessagesAndSupplementsResolveTheSameRoom() {
        for (suffix in variants) {
            val label = "学武楼$suffix"
            assertEquals(label, place, TaskUpdateEngine.matchKnownPlace(label, listOf(place)))
            assertEquals(label, place.name, CampusNotice.place("答辩在$label", listOf(place)).name)
            val fragment = requireNotNull(CompletionFragment.parse("地点在$label", null)) { label }
            assertTrue(label, ClassroomNumber.same(fragment.placeKeyword, place.name))
        }
        for (label in listOf("学武楼A-101", "学武楼Ａ－１０１", "学武楼a一零一")) {
            assertEquals(label, place, TaskUpdateEngine.matchKnownPlace(label, listOf(place)))
        }
    }

    @Test fun equivalentLabelsPreserveCoordinatesAndDoNotChangeEvidence() {
        val old = TaskEntity(id = 9, title = "课程答辩", placeKeyword = "学武楼一零一", placeId = 8)
        val raw = "课程答辩改到学武楼101"
        val item = ParsedProposalItem(ProposalAction.UPDATE, old, TaskPatch(placeKeyword = place.name),
            evidenceQuote = raw, sourceApp = "QQ", sourceTimestampMillis = null)
        val updated = TaskUpdateEngine.applyProposalUpdate(old, item, emptyList(), 1000).updatedTask
        assertEquals(old.placeId, updated.placeId)
        assertEquals(raw, updated.sourceQuote)
        val moved = TaskUpdateEngine.applyProposalUpdate(old, item.copy(
            patch = TaskPatch(placeKeyword = "学武楼一零二")), emptyList(), 1000).updatedTask
        assertNull(moved.placeId)
    }

    @Test fun doNotMergeDifferentRoomsOrGuessBetweenTwoCoordinates() {
        assertEquals("010", ClassroomNumber.key("零一零"))
        for (other in listOf("学武楼0101", "学武楼1010", "学武楼A101", "学文楼101", "101")) {
            assertFalse(other, ClassroomNumber.same(place.name, other))
        }
        val duplicates = listOf(place, place.copy(id = 2, name = "学武楼 一〇一室"))
        assertEquals(2, TaskUpdateEngine.placeCandidates("学武楼101", duplicates).size)
        assertNull(TaskUpdateEngine.matchKnownPlace("学武楼101", duplicates))
        assertEquals("学武楼1010", CampusNotice.place("答辩在学武楼1010", listOf(place)).name)
        assertEquals("学文楼101", CampusNotice.place("地点：学文楼一零一", listOf(place)).name)
    }

    @Test fun completeNoticePreservesOriginalTextAndResolvesRegisteredRoom() {
        val raw = "明天下午三点在学武楼一零一教室进行软件工程答辩"
        val result = LocalTaskParser().parse(raw, "QQ", 1_900_000_000_000L, emptyList(), listOf(place)).single()
        assertEquals(place.name, result.patch.placeKeyword)
        assertEquals(raw, result.evidenceQuote)
        assertEquals(place.name, CampusNotice.place("答辩 学武楼一〇一", listOf(place)).name)
    }

    @Test fun repeatedRoomInSupplementAddsOnlyNewRequirement() {
        val now = 1_900_000_000_000L
        val task = TaskEntity(id = 9, title = "课程答辩", placeKeyword = place.name, sourceTimestampMillis = now)
        val first = ParsedProposalItem(ProposalAction.CREATE, patch = TaskPatch(title = task.title),
            evidenceQuote = task.title, sourceApp = "QQ", sourceTimestampMillis = now,
            sourceType = SourceType.NOTIFICATION, notificationPackage = "com.tencent.mobileqq",
            notificationConversationKey = "a".repeat(64))
        val links = ConversationCompletion()
        links.remember(first, task, now)
        fun resolve(text: String): ParsedProposalItem {
            val item = requireNotNull(ConversationCompletion.fragment(text, "QQ", now + 1))
            return links.resolve(item.copy(notificationPackage = first.notificationPackage,
                notificationConversationKey = first.notificationConversationKey), listOf(task), now + 1)
        }
        assertEquals(ProposalAction.DUPLICATE, resolve("地点在学武楼一零一").action)
        val result = resolve("地点在学武楼一〇一，每组记得携带纸质报告")
        assertEquals(ProposalAction.UPDATE, result.action)
        assertEquals(TaskPatch(detailAppend = "每组记得携带纸质报告"), result.patch)
        assertEquals(ProposalAction.NEEDS_REVIEW, resolve("地点在学武楼一零二").action)
    }

    @Test fun preserveNamesAndUnrelatedNumbers() {
        for (text in listOf("五四广场", "三家村", "一食堂", "星期一", "高等数学一", "一教", "取件码一零一")) {
            assertEquals(text, ClassroomNumber.key(text))
        }
        assertEquals("一教101", ClassroomNumber.key("一教一零一"))
        assertEquals("学武楼120", ClassroomNumber.key("学武楼一百二十"))
        assertEquals("学武楼一百二", ClassroomNumber.key("学武楼一百二"))
    }
}
