package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.chat.DeleteImpact
import org.junit.Assert.assertEquals
import org.junit.Test

/** 删对话确认框的第一句:项目里的对话不删共享工作区,不说「和里面的文件都会删掉」。 */
class DeleteConversationDialogCopyTest {
    @Test fun onlyAChatOutsideAProjectSaysItsFilesGo() {
        assertEquals(R.string.drawer_delete_body, deleteBodyRes(DeleteImpact(runningTask = false, schedules = 0)))
        assertEquals(R.string.drawer_delete_body, deleteBodyRes(DeleteImpact(runningTask = true, schedules = 1, keptChildren = 2)))
        assertEquals(R.string.drawer_delete_body_project, deleteBodyRes(DeleteImpact(runningTask = false, schedules = 0, sharedWorkspace = true)))
    }
}
