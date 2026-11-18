// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.currentRecomposeScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.tooling.setObserver

/// What makes a retained view's content. Compose compares the holder by identity, so
/// replacing what it holds does not by itself compose anything again.
@Stable
internal class RetainedContentHolder {
    var content: (() -> View)? = null
    var followsBuilderReads = true
    var builtToken: Long = 0
    var opaque: Array<ProvidedValue<*>> = arrayOf()
    // Only for `debug.skipui.retain.log`
    var lastContext: ComposeContext? = null
    var lastToken: Long = 0
    var lastLocals: Map<*, *>? = null
    var lastWhy = ""
    var parentPass = 0
    var bodyPass = -1
    var bodyPassCount = 0
    var viewPass = -1
}

/// Builds and composes `content`, and leaves that composition alone for as long as `token`
/// and the context stay equal.
///
/// When a parent is composed again it builds its children again, and a bridged SwiftUI child
/// costs milliseconds: its body runs in Swift and each view and modifier crosses JNI. A list
/// that gains a row (a page of older messages, a sent message and each of its receipts) is
/// such a parent, and every row on screen was built and composed again in the same frame.
/// With a token that stands for everything the parent gives the view, an unchanged view is
/// skipped whole, the way Compose skips a composable whose parameters are equal: its content
/// is not even made.
///
/// Only parent-driven composition is skipped. State the content reads is followed as always:
/// a change composes the scope that read it. The token is the caller's promise that the view
/// the parent would build now is the one it built before.
///
/// The context is compared as well: a container says through it how a child is to be laid
/// out (a stack tells a child to fill it once it has learned that its content expands). A
/// modifier applied outside the retained view travels in the context, so it has to compare
/// equal from one composition to the next for the view to be skipped; one that makes a new
/// callback each time composes the view every time. `onGlobalFrameChange` keeps its own.
@OptIn(androidx.compose.runtime.InternalComposeApi::class)
@Composable
fun RenderRetained(token: Long, followsBuilderReads: Boolean, content: () -> View, context: ComposeContext) {
    if (!RetainedContentSettings.enabled) {
        content().Compose(context)
        return
    }
    val holder = remember { RetainedContentHolder() }
    holder.content = content
    holder.followsBuilderReads = followsBuilderReads
    CaptureOpaqueEnvironment(holder)
    if (RetainedContentSettings.logs) {
        val last = holder.lastContext
        // Compose does not skip anything under a provider whose static value changed
        val forced = !currentComposer.skipping && !currentComposer.inserting
        val locals = currentComposer.currentCompositionLocalMap as? Map<*, *>
        if (last == null) {
            holder.lastWhy = "first"
        } else if (holder.lastToken != token) {
            holder.lastWhy = "token changed"
        } else if (last != context) {
            holder.lastWhy = "context differs: modifier=${last.modifier != context.modifier} composer=${last.composer != context.composer} stateSaver=${last.stateSaver != context.stateSaver} scope=${last.scope != context.scope}"
        } else if (forced) {
            holder.lastWhy = "equal, but a provider above changed"
            val before = holder.lastLocals
            if (before != null && locals != null) {
                for ((local, value) in locals) {
                    if (before[local] != value) RetainedContentLog.note("  provider changed: " + RetainedContentLog.holderKind(value))
                }
                if (before.size != locals.size) RetainedContentLog.note("  provider count changed")
            }
        } else {
            holder.lastWhy = "equal"
        }
        RetainedContentLog.note("parent composed again: " + holder.lastWhy)
        holder.lastContext = context
        holder.lastToken = token
        holder.lastLocals = locals
        holder.parentPass += 1
    }
    RetainedContentBody(token, context, holder)
}

@OptIn(androidx.compose.runtime.InternalComposeApi::class)
@Composable
private fun RetainedContentBody(token: Long, context: ComposeContext, holder: RetainedContentHolder) {
    // The token has to be read here. Compose leaves a parameter that the function does not
    // use out of its comparison: passed only to be compared, a changed token built nothing.
    holder.builtToken = token
    if (RetainedContentSettings.logs) {
        if (holder.bodyPass == holder.parentPass) {
            RetainedContentLog.note("built again with no parent pass: the builder read a state that changed")
        } else if (holder.lastWhy == "equal") {
            RetainedContentLog.note("built again although equal and not forced: the builder read a state that changed")
        } else {
            RetainedContentLog.note("built: " + holder.lastWhy)
        }
        holder.bodyPass = holder.parentPass
        holder.bodyPassCount += 1
        RetainedInvalidationLog.watch(currentRecomposeScope, "row builder", currentComposer.composition)
    }
    // By default what the builder reads is followed, like any other composition: content built
    // from a model's property is built again when that property changes, token or no token.
    // A caller whose token stands for everything its builder draws from turns that off. A
    // builder often reads state that changes without changing what it builds (whether a
    // command is available now, asked of a session that publishes on every change of a list):
    // followed, that builds every retained view again each time, which is what the token is
    // there to avoid.
    val view = (if (!holder.followsBuilderReads || RetainedContentSettings.untrackedBuilder) {
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { holder.content?.invoke() }
    } else {
        holder.content?.invoke()
    }) ?: return
    // The environment values that cannot be compared, as they were when this content was
    // built: see CaptureOpaqueEnvironment
    CompositionLocalProvider(*holder.opaque) {
        RetainedContentView(view, context, holder)
    }
}

/// Notes the current environment values that cannot be compared (closures, and structs that
/// hold them).
///
/// Such a value counts as changed every time an ancestor supplies it, which is every time the
/// ancestor is composed, and each change composes every view that reads it. A retained view is
/// there to be left alone when its parent is composed again; its rows read several such values
/// (how to open a quoted message, how to draw a reply's picture), so they were all built again
/// anyway. The retained content is given these values as they were when it was last built: it
/// sees new ones when its token changes, like the closures it was built with.
@Composable
private fun CaptureOpaqueEnvironment(holder: RetainedContentHolder) {
    val environment = EnvironmentValues.shared
    val provided = ArrayList<ProvidedValue<*>>()
    for (key in environment.opaqueBridgedKeys.toList()) {
        val local = environment.bridgedCompositionLocal(key = key)
        val value = local.current
        if (value is EnvironmentSupport && value.isOpaque) {
            provided.add(local provides value)
        }
    }
    holder.opaque = provided.toTypedArray()
}

/// The built view composed in a scope of its own, so that state its bodies read composes it
/// again without calling the builder again.
@OptIn(androidx.compose.runtime.InternalComposeApi::class)
@Composable
private fun RetainedContentView(view: View, context: ComposeContext, holder: RetainedContentHolder) {
    if (RetainedContentSettings.logs) {
        if (holder.viewPass == holder.bodyPassCount) RetainedContentLog.note("its views ran again on their own")
        holder.viewPass = holder.bodyPassCount
        RetainedInvalidationLog.watch(currentRecomposeScope, "row views", currentComposer.composition)
    }
    view.Compose(context)
}

/// For `debug.skipui.retain.log`: has the log say what invalidated the scope this is called
/// in ("<what> invalidated by: ..."). Inline, so that the scope is the caller's.
@OptIn(androidx.compose.runtime.InternalComposeApi::class)
@Composable
internal inline fun LogWatchScope(what: String) {
    if (RetainedContentSettings.logs) {
        RetainedInvalidationLog.watch(currentRecomposeScope, what, currentComposer.composition)
        RetainedContentLog.note(what + " composed")
    }
}

/// Notes, for `debug.skipui.retain.log`, why a navigation destination was rendered again.
@androidx.compose.runtime.NonSkippableComposable
@Composable
internal fun LogDestinationRender(owner: Any, destination: Any?, arguments: Any, context: ComposeContext) {
    val last = remember { arrayOfNulls<Any>(4) }
    val why = when {
        last[0] == null -> "first"
        last[0] !== owner -> "the navigation stack is another object"
        last[1] !== destination -> "the destination closure is another object"
        last[2] != arguments -> "its arguments differ"
        last[3] != context -> "its context differs"
        else -> "nothing it is given changed"
    }
    RetainedContentLog.note("destination rendered: " + why)
    last[0] = owner
    last[1] = destination
    last[2] = arguments
    last[3] = context
}

/// Notes, for `debug.skipui.retain.log`, each environment value that a provider sets to a value
/// unequal to the one it set last: each such change composes every view that reads the value.
@androidx.compose.runtime.NonSkippableComposable
@Composable
internal fun LogEnvironmentChurn(values: Map<androidx.compose.runtime.ProvidableCompositionLocal<Any>, Any>) {
    val last = remember { HashMap<Any, Any>() }
    for ((local, value) in values) {
        val before = last[local]
        if (before == null && RetainedContentSettings.logsRecompositions) {
            // Level 3: which values the views of a new row set, by key
            val key = EnvironmentValues.shared.compositionLocals.entries.firstOrNull { it.value === local }?.key
            RetainedContentLog.note("environment set by a new view: " + key.toString().substringAfterLast('.'))
        }
        if (before != null && before != value) {
            val key = EnvironmentValues.shared.compositionLocals.entries.firstOrNull { it.value === local }?.key
            RetainedContentLog.note("environment set to an unequal value: " + key.toString().substringAfterLast('.') + " = " + RetainedContentLog.kind(value))
        }
        last[local] = value
    }
}

/// For `debug.skipui.retain.log`: names the state whose change made a retained view's builder
/// or its views run again.
@OptIn(androidx.compose.runtime.ExperimentalComposeRuntimeApi::class)
internal object RetainedInvalidationLog : androidx.compose.runtime.tooling.CompositionObserver {
    private val scopes = java.util.WeakHashMap<Any, String>()
    private val attached = java.util.WeakHashMap<Any, Any>()
    private val writers = java.util.WeakHashMap<Any, String>()

    init {
        // Who writes each state: a Swift `@State` (StateSupport) or a property of a Swift
        // observable (MutableStateBacking), and the Kotlin code the write came through.
        androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver { state ->
            val frames = Throwable().stackTrace
            val writer = frames.firstOrNull { it.className.startsWith("skip.") && !it.className.contains("Retained") }
            val through = frames.firstOrNull { it !== writer && (it.className.startsWith("skip.ui.") || it.className.startsWith("ioswa")) && !it.className.contains("Retained") && !it.className.contains("StateSupport") }
            // A state Compose writes itself (a list's layout, an animation) is named by what called it
            val caller = if (writer == null && RetainedContentSettings.logsEveryScope) outside(frames) else null
            synchronized(writers) {
                writers[state] = ((writer ?: caller)?.let { it.className.substringAfterLast('.') + "." + it.methodName } ?: "?") +
                    (through?.let { " via " + it.className.substringAfterLast('.') + "." + it.methodName } ?: "")
            }
        }
    }

    /// The first frame that is neither Compose's runtime nor this log.
    private fun outside(frames: Array<StackTraceElement>): StackTraceElement? {
        return frames.firstOrNull {
            !it.className.startsWith("androidx.compose.runtime.") && !it.className.startsWith("skip.ui.Retained") &&
                !it.className.startsWith("java.") && !it.className.startsWith("dalvik.") && !it.className.startsWith("kotlin.")
        }
    }

    private fun named(frame: StackTraceElement?): String {
        return frame?.let { it.className.substringAfterLast('.') + "." + it.methodName } ?: "?"
    }

    fun watch(scope: androidx.compose.runtime.RecomposeScope, what: String, composition: androidx.compose.runtime.Composition) {
        scopes[scope] = what
        if (!attached.containsKey(composition)) {
            attached[composition] = composition.setObserver(this)
        }
    }

    override fun onScopeInvalidated(scope: androidx.compose.runtime.RecomposeScope, value: Any?) {
        // `debug.skipui.retain.log 2`: every scope of a composition that holds a retained view
        val what = scopes[scope] ?: (if (RetainedContentSettings.logsEveryScope) "another scope" else return)
        val description = when (value) {
            null -> if (RetainedContentSettings.logsEveryScope) "an explicit invalidation from " + named(outside(Throwable().stackTrace)) else "an explicit invalidation"
            is androidx.compose.runtime.State<*> -> {
                val held = androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { value.value }
                val kind = (if (value.javaClass.name.contains("Derived")) "derived " else "") + RetainedContentLog.kind(held)
                // A Swift observable property or @State is a counter: tell them apart by identity
                val writer = synchronized(writers) { writers[value] }
                if (held is Int) {
                    kind + " state #" + (System.identityHashCode(value) % 100000) + " written by " + (writer ?: "?")
                } else if (RetainedContentSettings.logsEveryScope && writer != null) {
                    kind + " written by " + writer
                } else {
                    kind
                }
            }
            else -> value.javaClass.simpleName
        }
        RetainedContentLog.note(what + " invalidated by: " + description)
    }

    override fun onBeginComposition(composition: androidx.compose.runtime.tooling.ObservableComposition) {}
    private val entered = java.util.WeakHashMap<Any, Int>()
    private var enteredAgain = 0
    private var enteredFirst = 0

    /// `debug.skipui.retain.log 3`: how many scopes were composed for the first time and how
    /// many again, and (for one in eight, a stack trace each) which composable ran again.
    override fun onScopeEnter(scope: androidx.compose.runtime.RecomposeScope) {
        if (!RetainedContentSettings.logsRecompositions) return
        val count = (entered[scope] ?: 0) + 1
        entered[scope] = count
        if (count == 1) {
            RetainedContentLog.note("scopes composed first")
            enteredFirst += 1
            if (enteredFirst % 16 == 0) {
                // The composable and what called it: most scopes belong to helpers that every
                // view goes through, and it is the caller that says which views cost them.
                val frames = Throwable().stackTrace
                val first = outside(frames)
                val owner = first?.className?.substringBefore('$')
                val caller = frames.firstOrNull {
                    it !== first && it.className.substringBefore('$') != owner && outside(arrayOf(it)) != null &&
                        !it.className.startsWith("skip.ui.EnvironmentValues") && !it.className.startsWith("skip.ui.ModifiedContent") &&
                        !it.className.startsWith("skip.ui.RenderModifier") && !it.className.startsWith("skip.ui.ComposeContainerKt") &&
                        !it.className.startsWith("skip.ui.View") && !it.className.startsWith("skip.ui.ComposeBuilder") &&
                        !it.className.startsWith("skip.ui.Composer") && !it.className.startsWith("skip.ui.FlexiblePropagation")
                }
                RetainedContentLog.note("composed first (one in sixteen): " + named(first) + " <- " + named(caller))
            }
            return
        }
        RetainedContentLog.note("scopes composed again")
        enteredAgain += 1
        if (enteredAgain % 8 == 0) {
            RetainedContentLog.note("composed again (one in eight): " + named(outside(Throwable().stackTrace)))
        }
    }
    override fun onReadInScope(scope: androidx.compose.runtime.RecomposeScope, value: Any) {}
    override fun onScopeExit(scope: androidx.compose.runtime.RecomposeScope) {}
    override fun onEndComposition(composition: androidx.compose.runtime.tooling.ObservableComposition) {}
    override fun onScopeDisposed(scope: androidx.compose.runtime.RecomposeScope) {}
}

/// Counts of what happened to retained views, logged once a second under the tag SkipUIRetain.
internal object RetainedContentLog {
    private val counts = HashMap<String, Int>()
    private var flushPosted = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    init {
        // What changed: every state object applied, by the kind of value it now holds. A
        // retained view that keeps running again on its own reads one of these.
        androidx.compose.runtime.snapshots.Snapshot.registerApplyObserver { changed, _ ->
            for (state in changed) {
                val value = (state as? androidx.compose.runtime.State<*>)?.let { androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { it.value } }
                note("changed state -> " + kind(value))
            }
        }
    }

    /// A composition local's holder, by the kind of value it holds. Never the value's own
    /// description: an environment value can describe itself in megabytes.
    fun holderKind(holder: Any?): String {
        if (holder == null) return "null"
        val inner = try {
            holder.javaClass.declaredFields.firstOrNull()?.let { it.isAccessible = true; it.get(holder) }
        } catch (_: Throwable) {
            null
        }
        val value = if (inner is androidx.compose.runtime.State<*>) androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { inner.value } else inner
        return holder.javaClass.simpleName + "(" + kind(value) + ")"
    }

    fun kind(value: Any?): String = when (value) {
        null -> "null"
        is Boolean, is Number -> value.javaClass.simpleName
        is String -> "String"
        is EnvironmentSupport -> "EnvironmentSupport(" + (if (value.isOpaque) "opaque" else "comparable") + ")"
        else -> value.javaClass.name.split('.').takeLast(2).joinToString(".").take(70)
    }

    fun note(what: String) {
        synchronized(this) {
            counts[what] = (counts[what] ?: 0) + 1
            if (!flushPosted) {
                flushPosted = true
                handler.postDelayed({ flush() }, 1000)
            }
        }
    }

    private fun flush() {
        val line: String
        synchronized(this) {
            flushPosted = false
            line = counts.entries.sortedByDescending { it.value }.joinToString("; ") { "${it.value} x ${it.key}" }
            counts.clear()
        }
        // A warning: some phones drop an ordinary app's debug and info lines
        for (part in line.chunked(3500)) android.util.Log.w("SkipUIRetain", part)
    }
}

/// For measuring: `adb shell setprop debug.skipui.retain 0` (then restart the app) builds and
/// composes retained views as if they were not.
internal object RetainedContentSettings {
    val enabled: Boolean = property("debug.skipui.retain") != "0"
    /// `adb shell setprop debug.skipui.retain.log 1`: logs, under the tag SkipUIRetain, whether each
    /// retained view was skipped when its parent was composed again, and what kept it from it.
    private val logLevel: Int = property("debug.skipui.retain.log")?.toIntOrNull() ?: 0
    val logs: Boolean = logLevel >= 1
    /// `adb shell setprop debug.skipui.retain.log 2`: also names what invalidated any other scope
    /// of a composition that holds a retained view (the screen around a list, say), and what
    /// wrote the state or asked for the invalidation.
    val logsEveryScope: Boolean = logLevel >= 2
    /// `adb shell setprop debug.skipui.retain.log 3`: also counts the scopes composed for the
    /// first time and again, and names composables that ran again. Slow: for counting only.
    val logsRecompositions: Boolean = logLevel >= 3
    /// For measuring: `adb shell setprop debug.skipui.retain.untracked 1` builds retained content
    /// without following what the builder reads.
    val untrackedBuilder: Boolean = property("debug.skipui.retain.untracked") == "1"

    private fun property(name: String): String? = try {
        val systemProperties = Class.forName("android.os.SystemProperties")
        systemProperties.getMethod("get", String::class.java).invoke(null, name) as? String
    } catch (_: Throwable) {
        null
    }
}
