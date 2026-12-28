// 复刻 TVBox spider dex 的真实缺陷: 打包时 org/slf4j/** 被整体过滤, 但 Y.b 仍 implements
// org.slf4j.ILoggerFactory, 且调用点按 R8 改名后的签名 a(String):W.a 引用接口 —— 宿主补真
// slf4j-api 没用 (真库没这个签名, 且父 classloader 父优先会盖掉 spider 自己那份)。
// 缺失类必须合成回 jar 自己, 返回类型 W.a 才解析得到。这里用 ASM 造一个同形态的合成 jar,
// 断言注入后 "getSingleton → getLoggerFactory → a()" 这条链在父链无 slf4j 的 loader 下可执行。
package io.legado.desktop.help.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Slf4jShimInjectorTest {

    companion object {
        private const val API_FACTORY = "org/slf4j/ILoggerFactory"
        private const val BINDER = "org/slf4j/impl/StaticLoggerBinder"
        private const val W_A = "com/github/catvod/spider/merge/W/a"
        private const val Y_B = "com/github/catvod/spider/merge/Y/b"
        private const val Y_A = "com/github/catvod/spider/merge/Y/a"
        private const val PROBE = "probe/CallChain"
        private const val MARKER = "META-INF/legado-slf4j-shim.properties"

        /** jar 条目名 → 内部类名。 */
        private fun entryOf(internal: String) = "$internal.class"
    }

    // ------------------------------------------------------------ 合成 fixture

    private fun interfaceBytes(name: String, methods: List<Pair<String, String>>): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(
            Opcodes.V1_8,
            Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_INTERFACE,
            name, null, "java/lang/Object", null,
        )
        methods.forEach { (m, d) -> cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, m, d, null, null).visitEnd() }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun writeCtor(cw: ClassWriter, owner: String) {
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null)
        mv.visitCode()
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(1, 1)
        mv.visitEnd()
    }

    /** W.a —— 被 R8 从 org.slf4j.Logger 合并改名而来的日志接口。 */
    private fun wA(): ByteArray = interfaceBytes(
        W_A,
        listOf(
            "c" to "(Ljava/lang/String;Ljava/lang/Exception;)V",
            "getName" to "()Ljava/lang/String;",
        ),
    )

    /** Y.a —— W.a 的无状态实现。 */
    private fun yA(): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, Y_A, null, "java/lang/Object", arrayOf(W_A))
        writeCtor(cw, Y_A)
        run {
            val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "c", "(Ljava/lang/String;Ljava/lang/Exception;)V", null, null)
            mv.visitCode()
            mv.visitInsn(Opcodes.RETURN)
            mv.visitMaxs(0, 3)
            mv.visitEnd()
        }
        run {
            val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "getName", "()Ljava/lang/String;", null, null)
            mv.visitCode()
            mv.visitLdcInsn("nop")
            mv.visitInsn(Opcodes.ARETURN)
            mv.visitMaxs(1, 1)
            mv.visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    /** Y.b —— 已经 implements 接口、但接口本身没打进 jar 的那个实现类。 */
    private fun yB(): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, Y_B, null, "java/lang/Object", arrayOf(API_FACTORY))
        writeCtor(cw, Y_B)
        run {
            val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "a", "(Ljava/lang/String;)L$W_A;", null, null)
            mv.visitCode()
            mv.visitTypeInsn(Opcodes.NEW, Y_A)
            mv.visitInsn(Opcodes.DUP)
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, Y_A, "<init>", "()V", false)
            mv.visitInsn(Opcodes.ARETURN)
            mv.visitMaxs(2, 2)
            mv.visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    /** 调用链探针: 与 W.b.c()/W.b.e() 同形, 独播就是在这条链上炸的。 */
    private fun probe(): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, PROBE, null, "java/lang/Object", null)
        writeCtor(cw, PROBE)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "()Ljava/lang/Object;", null, null)
        mv.visitCode()
        // W.b.j() 会读这个静态字段做版本校验, fixture 得先把它引用出来, 注入器才看得到
        mv.visitFieldInsn(Opcodes.GETSTATIC, BINDER, "REQUESTED_API_VERSION", "Ljava/lang/String;")
        mv.visitInsn(Opcodes.POP)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BINDER, "getSingleton", "()L$BINDER;", false)
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, BINDER, "getLoggerFactory", "()L$API_FACTORY;", false)
        mv.visitLdcInsn("独播")
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, API_FACTORY, "a", "(Ljava/lang/String;)L$W_A;", true)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(2, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    /** 只引用非绑定类型的探针 (LoggerFactory.getLogger), 用于验证注入守卫不误伤。 */
    private fun loggerProbe(): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, PROBE, null, "java/lang/Object", null)
        writeCtor(cw, PROBE)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "()Ljava/lang/Object;", null, null)
        mv.visitCode()
        mv.visitLdcInsn("x")
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/slf4j/LoggerFactory", "getLogger", "(Ljava/lang/String;)Lorg/slf4j/Logger;", false)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(1, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun writeJar(file: File, classes: Map<String, ByteArray>) {
        file.parentFile?.mkdirs()
        ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zip ->
                classes.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            file.writeBytes(out.toByteArray())
        }
    }

    private fun entryNames(jar: File): Set<String> =
        java.util.zip.ZipFile(jar).use { zip ->
            zip.entries().asSequence().map { it.name }.toSet()
        }

    private fun fixture(withBinder: Boolean): File {
        val jar = File("build/test-ext/slf4j-shim-${if (withBinder) "binding" else "logger"}.jar")
        val classes = if (withBinder) {
            mapOf(
                entryOf(W_A) to wA(),
                entryOf(Y_A) to yA(),
                entryOf(Y_B) to yB(),
                entryOf(PROBE) to probe(),
            )
        } else {
            mapOf(entryOf(PROBE) to loggerProbe())
        }
        writeJar(jar, classes)
        return jar
    }

    // ------------------------------------------------------------ 用例

    @Test
    fun `缺失的 slf4j 绑定类被合成回 jar 且调用链可执行`() {
        val jar = fixture(withBinder = true)
        assertFalse("fixture 自身不应含 slf4j 类", entryNames(jar).any { it.startsWith("org/slf4j/") })

        Slf4jShimInjector.injectIfMissing(jar)
        // 幂等: 再跑一次不应重复写、不应抛
        Slf4jShimInjector.injectIfMissing(jar)

        val names = entryNames(jar)
        assertTrue("应补上接口: $names", entryOf(API_FACTORY) in names)
        assertTrue("应补上绑定器: $names", entryOf(BINDER) in names)
        assertTrue("应留下幂等 marker: $names", MARKER in names)
        assertTrue(
            "不应多造无关类, org/slf4j/ 条目: ${names.filter { it.startsWith("org/slf4j/") }}",
            names.count { it.startsWith("org/slf4j/") } == 2,
        )

        // 父链刻意不给 slf4j —— 与桌面端 extensionClassLoader 之上没有 slf4j 一致
        URLClassLoader(arrayOf(jar.toURI().toURL()), null).use { loader ->
            val binder = loader.loadClass("org.slf4j.impl.StaticLoggerBinder")
            val single = binder.getMethod("getSingleton").invoke(null)
            assertNotNull("getSingleton() 不应为 null", single)
            assertSame("getSingleton() 必须是单例", single, binder.getMethod("getSingleton").invoke(null))

            val factory = binder.getMethod("getLoggerFactory").invoke(single)
            assertNotNull("getLoggerFactory() 不应为 null (原缺陷正是这里拿不到工厂)", factory)

            // 版本串要过 W.b.j() 的 {"1.6","1.7"} startsWith 校验
            val version = binder.getField("REQUESTED_API_VERSION").get(null) as String
            assertTrue("REQUESTED_API_VERSION 应以 1.6/1.7 开头, 实际: $version",
                version.startsWith("1.6") || version.startsWith("1.7"))

            val logger = loader.loadClass("probe.CallChain").getMethod("run").invoke(null)
            assertNotNull("整条调用链应返回 logger", logger)
            assertEquals("nop", logger.javaClass.getMethod("getName").invoke(logger))
        }
    }

    @Test
    fun `只引用非绑定的 slf4j 类型时保持原样不注入`() {
        val jar = fixture(withBinder = false)
        Slf4jShimInjector.injectIfMissing(jar)

        val names = entryNames(jar)
        assertFalse(
            "LoggerFactory/Logger 不是我们能安全合成的形态, 不应注入: $names",
            names.any { it.startsWith("org/slf4j/") },
        )
        assertTrue("仍应留下 marker 免得每次重扫", MARKER in names)
    }
}
