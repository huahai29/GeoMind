package com.geomind.app

import com.geomind.app.ui.permissionsReady
import com.geomind.app.ui.suggestPlaceName
import org.junit.Assert.*
import org.junit.Test

class PrivacyCenterTest {
    @Test fun collapseOnlyWhenAllGrantedAndServiceConnected() {
        val all = List(4) { true }
        assertTrue(permissionsReady(all, true))
        assertFalse(permissionsReady(all, false))
        for (i in all.indices) assertFalse(permissionsReady(all.toMutableList().apply { set(i,false) },true))
    }

    @Test fun poiDoesNotOverwriteUserEdits() {
        assertEquals("学武楼", suggestPlaceName("",true,"学武楼"))
        assertEquals("学武楼", suggestPlaceName("旧地点",false," 学武楼 "))
        assertEquals("自习室", suggestPlaceName("自习室",true,"学武楼"))
        assertEquals("旧地点", suggestPlaceName("旧地点",false,null))
    }
}
