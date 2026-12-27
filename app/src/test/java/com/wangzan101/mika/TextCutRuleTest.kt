package com.wangzan101.mika

import com.wangzan101.mika.core.rules.CompiledCalls
import com.wangzan101.mika.media.Mimes
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 截短文字用 takeWhole(core/model/TextCut.kt),不对 String 用 take(Int):take 按 UTF-16 单元切,切点落在 emoji 中间时留下半个字符,
 * 发给模型、落盘、显示出来都是问号。源码里看不出 `.take(` 的接收者是字符串还是列表,所以查编译产物;列表、序列的 take 不受影响。
 * 这里查 app,core 的那一份在 RepoRulesTest.stringsAreCutWhole。
 */
class TextCutRuleTest {
    @Test fun stringsAreCutWhole() {
        val classes = CompiledCalls.classesOf(Mimes::class.java)
        assertTrue("没读到 app 的编译产物 $classes,这条规则没有真的在查", CompiledCalls.takeWholeCallers(classes).isNotEmpty())
        val baseline = setOf<String>()
        val bad = CompiledCalls.stringTakeCallers(classes) - baseline
        assertTrue("这些类对 String 用了 take(n) $bad:改成 takeWhole(n)(import com.wangzan101.mika.core.model.takeWhole);" +
            "取第一个字用 firstWhole()。确实只会遇到 ASCII、不想改的,把类名加进本条的 baseline 并写明原因", bad.isEmpty())
    }
}
