package com.wangzan101.mika.core.rules

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * 在编译产物里找「谁调用了某个方法」:读每个 .class 的常量池,不执行代码。
 * 给按类型才分得清的仓库规则用——源码里 `.take(` 看不出接收者是字符串还是列表,编译后是两个不同的方法。
 * core 和 app 的守门测试共用(各查各的产物)。
 */
object CompiledCalls {
    /** 取字符串开头若干个 UTF-16 单元的 `String.take(Int)`:会把 emoji 切成半个,见 [stringTakeCallers]。 */
    private const val STRINGS = "kotlin/text/StringsKt"
    private const val TEXT_CUT = "com/wangzan101/mika/core/model/TextCutKt"
    private const val STRING_INT = "(Ljava/lang/String;I)"

    /** [classes] 里对 String 调了 `take(Int)` 的类(内部类、lambda 归到外层类,写成 `包路径/类名`)。 */
    fun stringTakeCallers(classes: File): Set<String> = callers(classes, STRINGS, "take", STRING_INT)

    /** [classes] 里调了 `takeWhole` 的类;用来确认这次扫描确实读到了编译产物。 */
    fun takeWholeCallers(classes: File): Set<String> = callers(classes, TEXT_CUT, "takeWhole", STRING_INT)

    /** [type] 所在的编译产物(目录或 jar)。 */
    fun classesOf(type: Class<*>): File = File(type.protectionDomain.codeSource.location.toURI())

    /**
     * [classes](目录或 jar)里调用了 [owner] 的 [name]、且方法描述符以 [descriptorPrefix] 开头的类。
     * [owner] 是 JVM 内部名(`kotlin/text/StringsKt`)。
     */
    fun callers(classes: File, owner: String, name: String, descriptorPrefix: String): Set<String> {
        val hits = sortedSetOf<String>()
        val visit = { path: String, input: InputStream ->
            if (calls(input, owner, name, descriptorPrefix)) hits += path.removeSuffix(".class").substringBefore('$')
        }
        if (classes.isDirectory) {
            classes.walkTopDown().filter { it.isFile && it.extension == "class" }.forEach { f ->
                f.inputStream().buffered().use { visit(f.relativeTo(classes).invariantSeparatorsPath, it) }
            }
        } else if (classes.isFile) {
            ZipFile(classes).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") }.forEach { e ->
                    zip.getInputStream(e).buffered().use { visit(e.name, it) }
                }
            }
        }
        return hits
    }

    /** 读一个 .class 的常量池,看里面有没有指向那个方法的引用。 */
    private fun calls(input: InputStream, owner: String, name: String, descriptorPrefix: String): Boolean {
        val data = DataInputStream(input)
        if (data.readInt() != 0xCAFEBABE.toInt()) return false
        data.readUnsignedShort()
        data.readUnsignedShort()
        val count = data.readUnsignedShort()
        val text = arrayOfNulls<String>(count)
        val classNames = IntArray(count)
        val nameTypes = arrayOfNulls<IntArray>(count)
        val methodRefs = ArrayList<IntArray>()
        fun skip(n: Int) = data.readFully(ByteArray(n))
        var i = 1
        while (i < count) {
            when (val tag = data.readUnsignedByte()) {
                1 -> { val bytes = ByteArray(data.readUnsignedShort()); data.readFully(bytes); text[i] = String(bytes, Charsets.UTF_8) }
                3, 4 -> skip(4)
                // long 和 double 占两个位置
                5, 6 -> { skip(8); i++ }
                7 -> classNames[i] = data.readUnsignedShort()
                8, 16, 19, 20 -> skip(2)
                9, 17, 18 -> skip(4)
                10, 11 -> methodRefs += intArrayOf(data.readUnsignedShort(), data.readUnsignedShort())
                12 -> nameTypes[i] = intArrayOf(data.readUnsignedShort(), data.readUnsignedShort())
                15 -> skip(3)
                else -> error("unknown constant pool tag $tag")
            }
            i++
        }
        return methodRefs.any { ref ->
            val nameType = nameTypes[ref[1]] ?: return@any false
            text[classNames[ref[0]]] == owner && text[nameType[0]] == name && text[nameType[1]].orEmpty().startsWith(descriptorPrefix)
        }
    }
}
