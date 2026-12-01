package io.kest.ksp

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.isPublic
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.Modifier

const val TRANSACTIONAL = "io.kest.orm.Transactional"

const val METHOD_ASPECT = "io.kest.core.MethodAspect"

/** A method with a transaction ([ann], when @Transactional applies) and/or aspect annotations (`@Async`, your own `@MethodAspect` ones). */
class TxMethod(val fn: KSFunctionDeclaration, val ann: KSAnnotation?, val aspects: List<Pair<KSAnnotation, KSClassDeclaration>> = emptyList())

/** The aspect annotations on [t]: each paired with the wrapper class it names. */
private fun aspectsOn(t: com.google.devtools.ksp.symbol.KSAnnotated): List<Pair<KSAnnotation, KSClassDeclaration>> = t.annotations.mapNotNull { a ->
    val ad = a.annotationType.resolve().declaration as? KSClassDeclaration ?: return@mapNotNull null
    val w = ad.annotation(METHOD_ASPECT)?.classList("wrapper")?.firstOrNull() ?: return@mapNotNull null
    a to w
}.toList()

/** The methods of [decl] that must run in a transaction: marked themselves, or all public ones when the class is marked. */
fun txMethods(decl: KSClassDeclaration): List<TxMethod> {
    val classAnn = decl.annotation(TRANSACTIONAL)
    val classAspects = aspectsOn(decl)
    return decl.getDeclaredFunctions().filter { it.simpleName.asString() != "<init>" && Modifier.JAVA_STATIC !in it.modifiers }.mapNotNull { fn ->
        val own = fn.annotation(TRANSACTIONAL)
        val applies = fn.isPublic() && !fn.isAbstract
        val tx = own ?: classAnn?.takeIf { applies }
        val aspects = aspectsOn(fn).ifEmpty { if (applies) classAspects else emptyList() }
        if (tx == null && aspects.isEmpty()) null else TxMethod(fn, tx, aspects)
    }.toList()
}

fun KSClassDeclaration.hasTransactional(): Boolean = txMethods(this).isNotEmpty()

fun txClassName(decl: KSClassDeclaration) = decl.simpleName.asString() + "_Tx"

/**
 * `@Transactional`: for a class with transactional methods emits `<Class>_Tx`, a subclass that overrides those methods to run them in a transaction
 * (no proxies, no reflection). The generated module descriptor builds the subclass instead of the class.
 */
class TransactionalContributor : Contributor {
    private val done = HashSet<String>()

    override fun process(resolver: Resolver, env: Env) {
        // every @Injectable / @Controller class with a transaction or an aspect annotation on it or its methods (the aspect annotations may live in a library)
        val owners = LinkedHashMap<String, KSClassDeclaration>()
        for (marker in listOf("io.kest.core.Injectable", "io.kest.core.Controller"))
            resolver.getSymbolsWithAnnotation(marker).filterIsInstance<KSClassDeclaration>().filter { it.hasTransactional() }.forEach { owners[it.fqn] = it }
        for (owner in owners.values) if (done.add(owner.fqn)) generate(owner, env)
    }

    private fun generate(decl: KSClassDeclaration, env: Env) {
        fun fail(msg: String) = env.logger.error("${decl.fqn}: $msg", decl)
        val methods = txMethods(decl)
        if (methods.isEmpty()) return
        if (decl.annotation("io.kest.core.Injectable") == null && decl.annotation("io.kest.core.Controller") == null) { fail("@Transactional works on @Injectable and @Controller classes, which Kest builds"); return }
        val isOpen = Modifier.FINAL !in decl.modifiers && (decl.isJava || Modifier.OPEN in decl.modifiers || Modifier.ABSTRACT in decl.modifiers)
        if (!isOpen) { fail("a class with @Transactional methods must be `open` (the generated ${txClassName(decl)} subclasses it); declare it `open`, or apply the Kotlin allopen plugin to @Injectable"); return }
        val ctor = decl.primaryConstructor ?: decl.declarations.filterIsInstance<KSFunctionDeclaration>().filter { it.simpleName.asString() == "<init>" && it.isPublic() }.maxByOrNull { it.parameters.size }
        val params = ctor?.parameters ?: emptyList()
        if (params.any { it.hasDefault }) { fail("constructor parameters with default values are not supported on a @Transactional class (the generated subclass cannot repeat them)"); return }

        val lines = ArrayList<String>(); val opts = ArrayList<String>()
        // one wrapper instance per aspect class, built by the container when it is a provider, else with its no-argument constructor
        val wrapperClasses = methods.flatMap { m -> m.aspects.map { it.second } }.distinctBy { it.fqn }
        if (wrapperClasses.isNotEmpty() && methods.any { it.ann == null } && false) return
        for ((i, m) in methods.withIndex()) {
            val fn = m.fn; val n = fn.simpleName.asString()
            val isOpenFn = Modifier.FINAL !in fn.modifiers && (decl.isJava || Modifier.OPEN in fn.modifiers || Modifier.OVERRIDE in fn.modifiers || Modifier.ABSTRACT in fn.modifiers)
            when {
                fn.typeParameters.isNotEmpty() -> { fail("@Transactional method '$n' is generic, which is not supported"); return }
                fn.parameters.any { it.isVararg } -> { fail("@Transactional method '$n' has a vararg parameter, which is not supported"); return }
                !isOpenFn -> { fail("@Transactional method '$n' must be `open` (the generated ${txClassName(decl)} overrides it)"); return }
                !fn.isPublic() && Modifier.PROTECTED !in fn.modifiers -> { fail("@Transactional method '$n' must be public or protected"); return }
            }
            val ps = fn.parameters.mapIndexed { j, p -> (p.name?.asString() ?: "p$j") to p.type.resolve().render() }
            val ret = fn.returnType?.resolve()?.render() ?: "kotlin.Unit"
            val a = m.ann
            val vis = if (Modifier.PROTECTED in fn.modifiers) "protected " else ""
            val argNames = ps.joinToString { it.first }
            // A suspend method runs its transaction and its aspects as coroutines. The transaction is still bound to this thread: the
            // coroutine runs on it (see runSuspend), so `super` is reached on the same thread that opened the transaction.
            val isSuspend = Modifier.SUSPEND in fn.modifiers
            // innermost: the method itself, inside its transaction when it has one
            var body = "super.$n($argNames)"
            if (a != null) {
                val rb = a.classList("rollbackFor").joinToString { "${it.fqn}::class.java" }
                val nrb = a.classList("noRollbackFor").joinToString { "${it.fqn}::class.java" }
                opts += "private val ${txClassName(decl)}_O$i = io.kest.orm.TransactionOptions(io.kest.orm.Propagation.${a.enumName("propagation", "REQUIRED")}, io.kest.orm.Isolation.${a.enumName("isolation", "DEFAULT")}, " +
                    "${a.bool("readOnly")}, ${a.int("timeout", 0)}, listOf($rb), listOf($nrb))"
                val inside = if (isSuspend) "io.kest.core.runSuspend { $body }" else body
                body = "__tx!!.run(${kstr(a.string("value"))}, ${txClassName(decl)}_O$i) { $inside }"
            }
            // aspects wrap that, the first one written outermost
            for ((j, asp) in m.aspects.withIndex().reversed()) {
                val (ann, wrapper) = asp
                val expr = renderAnnotationOrNull(ann) ?: run { fail("the annotation @${ann.shortName.asString()} on '$n' has an argument the processor cannot copy into generated code"); return }
                val inner = body
                val wrapperRef = "__w${wrapperClasses.indexOfFirst { it.fqn == wrapper.fqn }}"
                body = if (isSuspend)
                    "$wrapperRef.aroundSuspend($expr, io.kest.core.SuspendMethodCall(this, ${kstr(decl.simpleName.asString())}, ${kstr(n)}, arrayOf<Any?>($argNames)) { $inner })"
                else
                    "$wrapperRef.around($expr, io.kest.core.MethodCall(this, ${kstr(decl.simpleName.asString())}, ${kstr(n)}, arrayOf<Any?>($argNames)) { $inner })"
            }
            val needsCast = m.aspects.isNotEmpty()
            val kw = if (isSuspend) "suspend " else ""
            lines += "    ${vis}override ${kw}fun $n(${ps.joinToString { "${it.first}: ${it.second}" }}): $ret = ${if (needsCast) "($body) as $ret" else body}"
        }
        val pkg = decl.packageName.asString(); val name = txClassName(decl)
        val hasTx = methods.any { it.ann != null }
        val ctorParams = params.mapIndexed { i, p -> "${p.name?.asString() ?: "p$i"}: ${p.type.resolve().render()}" } +
            (if (hasTx) listOf("private val __tx: io.kest.orm.TransactionManagers?") else emptyList()) +
            wrapperClasses.mapIndexed { i, w -> "private val __w$i: ${w.fqn}" }
        val source = buildString {
            appendLine("// Generated by kest-processor. Do not edit.")
            appendLine("@file:Suppress(\"ClassName\")")
            if (pkg.isNotEmpty()) appendLine("package $pkg")
            appendLine()
            opts.forEach { appendLine(it) }
            appendLine()
            appendLine("class $name(${ctorParams.joinToString()}) : ${decl.fqn}(${params.mapIndexed { i, p -> p.name?.asString() ?: "p$i" }.joinToString()}) {")
            lines.forEach { appendLine(it) }
            appendLine("}")
        }
        val file = decl.containingFile
        env.codegen.createNewFile(if (file != null) Dependencies(false, file) else Dependencies(false), pkg, name).bufferedWriter().use { it.write(source) }
    }
}
