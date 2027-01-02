package com.wangzan101.mika.cap.web.cdp

/** WebView 的调试接口由整个进程共享。只在首个网页标签就绪至最后一个标签关闭期间打开。 */
internal class WebDebugSwitch(private val setEnabled: (Boolean) -> Unit) {
    private val active = mutableSetOf<Any>()

    @Synchronized fun acquire(owner: Any) {
        if (active.isEmpty()) setEnabled(true)
        active.add(owner)
    }

    @Synchronized fun release(owner: Any) {
        if (active.remove(owner) && active.isEmpty()) setEnabled(false)
    }
}
