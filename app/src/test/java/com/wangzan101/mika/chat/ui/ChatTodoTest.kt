package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.TaskTodo
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTodoTest {
    @Test fun directTaskCardReplacesAndClearsTheWorkingPlan() {
        val start = Exchange("查询", emptyList(), ExchangeStatus.Working, true)
        val todos = listOf(TaskTodo("查日期", false))
        val running = TaskState.Running(1, "", todos = todos)
        val updated = ChatReduce.state(start, running) { it }
        assertEquals(todos, updated.todos)
        assertEquals(emptyList<TaskTodo>(), ChatReduce.state(updated, running.copy(todos = emptyList())) { it }.todos)
    }
}
