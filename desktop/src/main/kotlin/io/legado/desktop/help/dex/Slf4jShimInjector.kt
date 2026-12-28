// TVBox spider dex 的 "NoClassDefFoundError: org/slf4j/ILoggerFactory" 不是宿主少库: dex 里
// Y.b / Y.d 已经 implements org.slf4j.ILoggerFactory, 但打包时 org/slf4j/** 被整体过滤掉,
// 接口和 StaticLoggerBinder 都没进产物 (dex class_defs 里一个 org/slf4j 类都没有)。
// 给宿主补真 slf4j-api 也没用 —— 接口方法被 R8 改名成 a(String):W.a, 真库没这个签名, 只会把
// NoClassDefFoundError 换成 NoSuchMethodError; 而且真库在父 classloader, 父优先会盖掉 spider
// 自己那份。正解是把缺失的类合成回 spider 自己的 jar: 同 jar同 classloader, 返回类型 W.a 才
// 解析得到。
//
// 合成依据是 jar 里**真实的调用面** (ASM 扫出来的 invoke/get 指令), 不写死某个 spider 的 API:
// 方法签名直接取调用点的描述符, 返回接口时优先实例化 jar 里已有的实现类 (Y.b 那种 NOP 工厂),
// 没有才现造一个。仅当缺失类型落在 slf4j 绑定模式 (ILoggerFactory / StaticLoggerBinder) 上才
// 动手, 其余 org.slf4j 引用保持原样, 免得把清楚的 NoClassDefFoundError 变成 NPE。
//
// 幂等: 处理完往 jar 里写一个 marker 条目, 下次直接短路, 不必每次加载 spider 都全量扫 class。
package io.legado.desktop.help.dex

import io.legado.app.utils.FileUtilsBase
import io.legado.app.utils.atomicWriteTempPath
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object Slf4jShimInjector {

    private const val SHIM = "org/slf4j/"
    private const val API_FACTORY = "org/slf4j/ILoggerFactory"
    private const val BINDER = "org/slf4j/impl/StaticLoggerBinder"
    private const val MARKER = "META-INF/legado-slf4j-shim.properties"
    private const val MARKER_BODY = "version=1\n"

    // slf4j 1.x 的 REQUESTED_API_VERSION: W.b.j() 拿它对 {"1.6","1.7"} 逐个 startsWith,
    // 不匹配只刷警告不抛, 但没理由留个脏输出。
    private const val API_VERSION = "1.7.36"

    /** jar 已含 marker → 直接跳过; 否则扫描并在需要时合成 + 回写。 */
    fun injectIfMissing(jarFile: File) {
        if (!jarFile.isFile) return
        val entries = readZip(jarFile)
        if (entries.isEmpty()) return
        if (entries.containsKey(MARKER)) return

        val analysis = analyze(entries)
        val defined = entries.keys
            .filter { it.endsWith(".class") }
            .mapTo(HashSet()) { it.removeSuffix(".class") }
        val missing = analysis.typeRefs
            .filter { it.startsWith(SHIM) && it !in defined }
        // 只认 slf4j 绑定模式; 别的 org.slf4j 引用 (LoggerFactory.getLogger 之类) 原样留着
        if (missing.isEmpty() || (API_FACTORY !in missing && BINDER !in missing)) {
            entries[MARKER] = MARKER_BODY.toByteArray()
            writeZip(jarFile, entries)
            return
        }

        val ctx = GenCtx(analysis)
        // 先接口后类: 类的方法要实例化接口实现类, 得先知道接口长什么样
        missing.filter { analysis.isInterface(it) }.forEach { name ->
            val shim = analysis.shims.getValue(name)
            val bytes = synthInterface(shim)
            entries["$name.class"] = bytes
            ctx.registerSynthetic(name, bytes, isInterface = true)
        }
        missing.filterNot { analysis.isInterface(it) }.forEach { name ->
            val shim = analysis.shims.getValue(name)
            val bytes = synthClass(shim, ctx)
            entries["$name.class"] = bytes
            ctx.registerSynthetic(name, bytes, isInterface = false)
        }
        entries.putAll(ctx.generated)
        entries[MARKER] = MARKER_BODY.toByteArray()
        writeZip(jarFile, entries)
    }

    // ---------------------------------------------------------------- 扫描

    private class MethodUsage(val name: String, val desc: String, val itf: Boolean, val isStatic: Boolean)
    private class FieldUsage(val name: String, val desc: String, val isStatic: Boolean)

    private class ShimRef(val internalName: String) {
        val methods = LinkedHashMap<String, MethodUsage>()
        val fields = LinkedHashMap<String, FieldUsage>()
    }

    private class ClassShape(
        val internalName: String,
        val access: Int,
        val interfaces: List<String>,
        val instanceFields: Int,
        val declared: Set<String>,          // "name desc"
        val abstractMethods: Set<String>,   // "name desc"
    ) {
        val isInterface get() = access and Opcodes.ACC_INTERFACE != 0
        val isConcrete get() = access and (Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT) == 0
        val hasNoArgCtor get() = "<init> ()V" in declared
    }

    private class Analysis {
        val shims = LinkedHashMap<String, ShimRef>()
        val shapes = LinkedHashMap<String, ClassShape>()
        val typeRefs = LinkedHashSet<String>()
        val interfaceOwners = LinkedHashSet<String>()
        /** 接口 → jar 里实现了它的具体类 */
        val implementors = LinkedHashMap<String, MutableList<String>>()

        fun isInterface(name: String): Boolean =
            name in interfaceOwners || shapes.values.any { name in it.interfaces }
    }

    private fun analyze(entries: Map<String, ByteArray>): Analysis {
        val a = Analysis()
        entries.forEach { (path, bytes) ->
            if (!path.endsWith(".class") || !bytes.isClassFile()) return@forEach
            val reader = ClassReader(bytes)
            var name = reader.className
            var access = 0
            var interfaces: List<String> = emptyList()
            var instanceFields = 0
            val declared = HashSet<String>()
            val abstracts = HashSet<String>()
            reader.accept(object : ClassVisitorAdapter() {
                override fun visit(version: Int, acc: Int, n: String?, signature: String?, superName: String?, ifaces: Array<out String>?) {
                    name = n ?: reader.className
                    access = acc
                    interfaces = ifaces?.toList() ?: emptyList()
                }

                override fun visitField(acc: Int, fn: String?, desc: String?, signature: String?, value: Any?): FieldVisitor? {
                    if (acc and Opcodes.ACC_STATIC == 0) instanceFields++
                    if (name.startsWith(SHIM)) {
                        a.shims.getOrPut(name) { ShimRef(name) }
                            .fields.putIfAbsent("$fn $desc", FieldUsage(fn!!, desc!!, acc and Opcodes.ACC_STATIC != 0))
                    }
                    desc?.let { a.recordTypes(it) }
                    return null
                }

                override fun visitMethod(acc: Int, mn: String?, md: String?, signature: String?, ex: Array<out String>?): MethodVisitor? {
                    if (mn == null || md == null) return null
                    declared.add("$mn $md")
                    if (acc and Opcodes.ACC_ABSTRACT != 0) abstracts.add("$mn $md")
                    a.recordTypes(md)
                    // 指令级回调挂在 MethodVisitor 上 (ClassVisitor 没有); 抽象方法无代码, 不必往下传
                    if (acc and Opcodes.ACC_ABSTRACT != 0) return null
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitFieldInsn(opcode: Int, owner: String?, fn: String?, desc: String?) {
                            if (owner == null || fn == null || desc == null) return
                            a.recordTypes(desc)
                            if (owner.startsWith(SHIM)) {
                                val isStatic = opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC
                                a.shims.getOrPut(owner) { ShimRef(owner) }
                                    .fields.putIfAbsent("$fn $desc", FieldUsage(fn, desc, isStatic))
                                a.typeRefs.add(owner)
                            }
                        }

                        override fun visitMethodInsn(opcode: Int, owner: String?, mn: String?, md: String?, itf: Boolean) {
                            if (owner == null || mn == null || md == null) return
                            a.recordTypes(md)
                            if (owner.startsWith(SHIM)) {
                                val isStatic = opcode == Opcodes.INVOKESTATIC
                                a.shims.getOrPut(owner) { ShimRef(owner) }
                                    .methods.putIfAbsent("$mn $md", MethodUsage(mn, md, itf, isStatic))
                                a.typeRefs.add(owner)
                                if (itf) a.interfaceOwners.add(owner)
                            }
                        }

                        override fun visitTypeInsn(opcode: Int, type: String?) {
                            type ?: return
                            a.typeRefs.add(type.removePrefix("[").removePrefix("L").removeSuffix(";"))
                        }

                        override fun visitLdcInsn(cst: Any?) {
                            if (cst is Type && cst.sort == Type.OBJECT) a.typeRefs.add(cst.internalName)
                        }

                        override fun visitTryCatchBlock(start: Label?, end: Label?, handler: Label?, type: String?) {
                            type?.let { a.typeRefs.add(it) }
                        }
                    }
                }
            }, 0)
            a.shapes[name] = ClassShape(name, access, interfaces, instanceFields, declared, abstracts)
        }
        a.shapes.values.forEach { shape ->
            shape.interfaces.forEach { iface ->
                if (shape.isConcrete) a.implementors.getOrPut(iface) { mutableListOf() }.add(shape.internalName)
            }
        }
        // 只被描述符提到、没有调用点的类型也要补, 否则类加载时同样缺
        a.typeRefs.filter { it.startsWith(SHIM) }.forEach { a.shims.getOrPut(it) { ShimRef(it) } }
        return a
    }

    private fun Analysis.recordTypes(desc: String) {
        var i = desc.indexOf('L')
        while (i >= 0) {
            val end = desc.indexOf(';', i)
            if (end < 0) break
            typeRefs.add(desc.substring(i + 1, end))
            i = desc.indexOf('L', end)
        }
    }

    /** ASM 默认实现, 只覆盖需要的几个回调。 */
    private open class ClassVisitorAdapter : ClassVisitor(Opcodes.ASM9)

    // ---------------------------------------------------------------- 合成

    private class GenCtx(val analysis: Analysis) {
        val generated = LinkedHashMap<String, ByteArray>()
        val inProgress = HashSet<String>()
        var counter = 0

        /** 已合成类也登记成 shape, 后续方法返回它时才能 new。 */
        fun registerSynthetic(name: String, bytes: ByteArray, isInterface: Boolean) {
            val reader = ClassReader(bytes)
            val declared = HashSet<String>()
            val abstracts = HashSet<String>()
            var instanceFields = 0
            reader.accept(object : ClassVisitorAdapter() {
                override fun visitField(acc: Int, fn: String?, desc: String?, signature: String?, value: Any?): FieldVisitor? {
                    if (acc and Opcodes.ACC_STATIC == 0) instanceFields++
                    if (fn != null && desc != null) declared.add("$fn $desc")
                    return null
                }

                override fun visitMethod(acc: Int, mn: String?, md: String?, signature: String?, ex: Array<out String>?): MethodVisitor? {
                    if (mn != null && md != null) {
                        declared.add("$mn $md")
                        if (acc and Opcodes.ACC_ABSTRACT != 0) abstracts.add("$mn $md")
                    }
                    return null
                }
            }, 0)
            val access = Opcodes.ACC_PUBLIC or if (isInterface) Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT else Opcodes.ACC_SUPER
            analysis.shapes[name] = ClassShape(name, access, emptyList(), instanceFields, declared, abstracts)
        }

        /** 接口的全部抽象方法 (含继承), 供生成实现类用。 */
        fun allAbstractMethods(iface: String, seen: MutableSet<String> = HashSet()): List<Pair<String, String>> {
            if (!seen.add(iface)) return emptyList()
            val shape = analysis.shapes[iface] ?: return emptyList()
            val own = shape.abstractMethods.map { it.split(' ', limit = 2).let { p -> p[0] to p[1] } }
            return own + shape.interfaces.flatMap { allAbstractMethods(it, seen) }
        }

        /**
         * 拿到 type 的可实例化类: 优先 jar 里现成的具体实现 (slf4j 的 NOP 工厂就在这里),
         * 没有就现造一个实现类。返回 null 表示确实造不出来, 调用点退回默认值。
         */
        fun instantiable(type: String): String? {
            val shape = analysis.shapes[type]
            if (shape != null && shape.isConcrete && shape.hasNoArgCtor) return type
            if (shape != null && !shape.isInterface) return null
            // 接口 (或尚未登记的缺失接口): 找实现类
            val candidates = analysis.implementors[type]
                ?.mapNotNull { analysis.shapes[it] }
                ?.filter { it.isConcrete && it.hasNoArgCtor }
                .orEmpty()
            if (candidates.isNotEmpty()) {
                // 无状态的 NOP 工厂字段最少 (Substitute 工厂自带 map+队列), 优先选它
                return candidates.minByOrNull { it.instanceFields }!!.internalName
            }
            if (shape == null || !shape.isInterface) return null
            if (type in inProgress) return null
            inProgress.add(type)
            try {
                val name = "org/slf4j/impl/LegadoShim${counter++}"
                val bytes = synthImpl(name, type, this)
                generated["$name.class"] = bytes
                registerSynthetic(name, bytes, isInterface = false)
                analysis.implementors.getOrPut(type) { mutableListOf() }.add(name)
                return name
            } finally {
                inProgress.remove(type)
            }
        }
    }

    private fun synthInterface(shim: ShimRef): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(
            Opcodes.V1_8,
            Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_INTERFACE,
            shim.internalName, null, "java/lang/Object", null,
        )
        shim.methods.values.forEach { m ->
            cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, m.name, m.desc, null, null).visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun synthClass(shim: ShimRef, ctx: GenCtx): ByteArray {
        val self = shim.internalName
        val selfType = Type.getObjectType(self)
        val needsSingleton = shim.methods.values.any { m ->
            m.isStatic && Type.getReturnType(m.desc).let { it.sort == Type.OBJECT && it.internalName == self }
        }
        val factoryImpl = factoryImplFor(shim, ctx)

        val cw = ClassWriter(0)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, self, null, "java/lang/Object", null)
        if (needsSingleton) {
            cw.visitField(
                Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                "INSTANCE", selfType.descriptor, null, null,
            ).visitEnd()
        }
        shim.fields.values.forEach { f ->
            val ret = Type.getType(f.desc)
            val isConst = ret.sort == Type.OBJECT && ret.internalName == "java/lang/String"
            val value: Any? = when {
                !isConst -> null
                f.name == "REQUESTED_API_VERSION" -> API_VERSION
                else -> ""
            }
            val access = Opcodes.ACC_PUBLIC or
                (if (f.isStatic) Opcodes.ACC_STATIC else 0) or
                (if (f.isStatic) Opcodes.ACC_FINAL else 0)
            cw.visitField(access, f.name, f.desc, null, value).visitEnd()
        }

        // 自身无参构造 (getSingleton 的单例要用); 调用点若还 new 了别的签名一并补上
        val ctors = LinkedHashSet<String>().apply {
            add("()V")
            shim.methods.keys.filter { it.startsWith("<init> ") }.forEach { add(it.removePrefix("<init> ")) }
        }
        ctors.forEach { desc -> emitCtor(cw, desc) }

        shim.methods.values.filter { it.name != "<init>" }.forEach { m ->
            emitMethod(cw, m, ctx, self, needsSingleton, factoryImpl)
        }
        if (needsSingleton) {
            val mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null)
            mv.visitCode()
            mv.visitTypeInsn(Opcodes.NEW, self)
            mv.visitInsn(Opcodes.DUP)
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, self, "<init>", "()V", false)
            mv.visitFieldInsn(Opcodes.PUTSTATIC, self, "INSTANCE", selfType.descriptor)
            mv.visitInsn(Opcodes.RETURN)
            mv.visitMaxs(3, 0)
            mv.visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun emitCtor(cw: ClassWriter, desc: String) {
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", desc, null, null)
        mv.visitCode()
        val args = Type.getArgumentTypes(desc)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        var slot = 1
        args.forEach { arg ->
            mv.visitVarInsn(arg.getOpcode(Opcodes.ILOAD), slot)
            slot += arg.size
        }
        // 参数与本方法无关, 丢掉后链到 Object; JVM 不校验构造器是否真的转发
        repeat(args.size) { mv.visitInsn(Opcodes.POP) }
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(slot + 1, slot)
        mv.visitEnd()
    }

    /** getLoggerFactoryClassStr() 这类要回工厂类名的 String 方法用; 找不到就空串。 */
    private fun factoryImplFor(shim: ShimRef, ctx: GenCtx): String? {
        val ret = shim.methods.values
            .firstOrNull { it.name == "getLoggerFactory" }
            ?.let { Type.getReturnType(it.desc) }
            ?.takeIf { it.sort == Type.OBJECT }
            ?.internalName
            ?: return null
        return runCatching { ctx.instantiable(ret) }.getOrNull()
    }

    private fun emitMethod(
        cw: ClassWriter,
        m: MethodUsage,
        ctx: GenCtx,
        self: String,
        selfSingleton: Boolean,
        factoryImpl: String?,
    ) {
        val access = Opcodes.ACC_PUBLIC or (if (m.isStatic) Opcodes.ACC_STATIC else 0)
        val mv = cw.visitMethod(access, m.name, m.desc, null, null)
        mv.visitCode()
        val ret = Type.getReturnType(m.desc)
        when {
            // slf4j 的 StaticLoggerBinder.getSingleton(): 每次 new 会让绑定检测拿到不同实例, 走单例
            m.isStatic && ret.sort == Type.OBJECT && ret.internalName == self && selfSingleton -> {
                mv.visitFieldInsn(Opcodes.GETSTATIC, self, "INSTANCE", Type.getObjectType(self).descriptor)
                mv.visitInsn(Opcodes.ARETURN)
            }
            !m.isStatic && ret.sort == Type.OBJECT && ret.internalName == self -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0)
                mv.visitInsn(Opcodes.ARETURN)
            }
            // String 且名字像 "取实现类名" (slf4j 的 getLoggerFactoryClassStr): 回真实工厂类名
            ret.sort == Type.OBJECT && ret.internalName == "java/lang/String" && m.name.contains("ClassStr") -> {
                // slf4j 原版回的是点分全名 ("a.b.C"), 直接塞内部名会污染绑定检测的提示文案
                mv.visitLdcInsn(factoryImpl?.replace('/', '.') ?: "")
                mv.visitInsn(Opcodes.ARETURN)
            }
            ret.sort == Type.OBJECT -> {
                val impl = ctx.instantiable(ret.internalName)
                if (impl != null) {
                    mv.visitTypeInsn(Opcodes.NEW, impl)
                    mv.visitInsn(Opcodes.DUP)
                    mv.visitMethodInsn(Opcodes.INVOKESPECIAL, impl, "<init>", "()V", false)
                    mv.visitInsn(Opcodes.ARETURN)
                } else {
                    mv.visitInsn(Opcodes.ACONST_NULL)
                    mv.visitInsn(Opcodes.ARETURN)
                }
            }
            ret.sort == Type.ARRAY -> {
                mv.visitInsn(Opcodes.ACONST_NULL)
                mv.visitInsn(Opcodes.ARETURN)
            }
            ret.sort == Type.VOID -> mv.visitInsn(Opcodes.RETURN)
            ret.sort == Type.BOOLEAN || ret.sort == Type.BYTE || ret.sort == Type.CHAR ||
                ret.sort == Type.SHORT || ret.sort == Type.INT -> {
                mv.visitInsn(Opcodes.ICONST_0)
                mv.visitInsn(Opcodes.IRETURN)
            }
            ret.sort == Type.FLOAT -> {
                mv.visitInsn(Opcodes.FCONST_0)
                mv.visitInsn(Opcodes.FRETURN)
            }
            ret.sort == Type.LONG -> {
                mv.visitInsn(Opcodes.LCONST_0)
                mv.visitInsn(Opcodes.LRETURN)
            }
            ret.sort == Type.DOUBLE -> {
                mv.visitInsn(Opcodes.DCONST_0)
                mv.visitInsn(Opcodes.DRETURN)
            }
            else -> {
                mv.visitInsn(Opcodes.ACONST_NULL)
                mv.visitInsn(Opcodes.ARETURN)
            }
        }
        // 方法体不读入参, 栈用不满参数宽度, 但 maxLocals 必须装得下入参 (实例方法还有 this)
        val argsSize = Type.getArgumentTypes(m.desc).sumOf { it.size }
        mv.visitMaxs(maxOf(2, argsSize + 1), argsSize + if (m.isStatic) 0 else 1)
        mv.visitEnd()
    }

    /** 没有现成实现类时造一个: 接口的每个抽象方法给默认实现, 返回接口类型就再往下造一层。 */
    private fun synthImpl(name: String, iface: String, ctx: GenCtx): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, name, null, "java/lang/Object", arrayOf(iface))
        emitCtor(cw, "()V")
        ctx.allAbstractMethods(iface).forEach { (mn, md) ->
            emitMethod(
                cw,
                MethodUsage(mn, md, itf = false, isStatic = false),
                ctx,
                self = name,
                selfSingleton = false,
                factoryImpl = null,
            )
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    // ---------------------------------------------------------------- zip io

    private fun ByteArray.isClassFile(): Boolean =
        size >= 4 && this[0] == 0xCA.toByte() && this[1] == 0xFE.toByte() &&
            this[2] == 0xBA.toByte() && this[3] == 0xBE.toByte()

    private fun readZip(file: File): LinkedHashMap<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipFile(file).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                if (!entry.isDirectory) {
                    entries[entry.name] = zip.getInputStream(entry).use { it.readBytes() }
                }
            }
        }
        return entries
    }

    /**
     * 产物已就位才注入, 直接覆盖会与并发加载/另一个桌面实例交叉写坏 —— 与 DexJarConverter.produce
     * 同款: 临时文件写完再原子替换。首次注入发生在 URLClassLoader 打开该 jar 之前, 不会撞文件锁。
     */
    private fun writeZip(file: File, entries: Map<String, ByteArray>) {
        val bytes = ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zipOut ->
                entries.forEach { (name, content) ->
                    zipOut.putNextEntry(ZipEntry(name))
                    zipOut.write(content)
                    zipOut.closeEntry()
                }
            }
            out.toByteArray()
        }
        val dir = file.parentFile ?: error("产物目录不可用: ${file.path}")
        val tmp = File(atomicWriteTempPath(File(dir, file.name).path))
        try {
            tmp.writeBytes(bytes)
            FileUtilsBase.replaceFileAtomically(tmp, file)
        } finally {
            if (tmp.isFile) tmp.delete()
        }
    }
}
