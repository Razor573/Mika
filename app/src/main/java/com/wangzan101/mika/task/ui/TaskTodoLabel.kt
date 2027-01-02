package com.wangzan101.mika.task.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.core.agent.TaskTodo

internal fun TaskTodo.Status.labelRes(): Int = when (this) {
    TaskTodo.Status.Pending -> R.string.calls_summary_pending
    TaskTodo.Status.InProgress -> R.string.task_running
    TaskTodo.Status.Done -> R.string.plans_done
    TaskTodo.Status.Blocked -> R.string.task_todo_blocked
}
