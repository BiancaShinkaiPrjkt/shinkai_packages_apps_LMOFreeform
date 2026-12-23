package com.libremobileos.freeform.server.ui

import android.os.IBinder
import android.os.IInterface
import android.util.Slog
import com.libremobileos.freeform.server.SystemServiceHolder
import java.lang.reflect.Method

/**
 * Raises an existing overlay window without removing and re-adding it. Re-attaching the view
 * destroys its SurfaceTexture and therefore the surface backing the virtual display.
 *
 * The freeform server runs in system_server, so its overlay WindowTokens live in the same
 * WindowManagerService process. Same-type overlay windows are ordered by their WindowToken
 * position inside a DisplayArea. Moving the token to the top of its DisplayArea and assigning
 * window layers changes the visual Z-order while preserving focus, gestures and app state.
 */
object FreeformZOrder {
    private const val TAG = "LMOFreeform/ZOrder"
    private const val POSITION_TOP = Int.MAX_VALUE

    @Volatile
    private var failureLogged = false

    fun bringToFront(window: FreeformWindow) {
        val view = window.freeformLayout ?: return
        val windowManagerService = resolveWindowManagerService(window) ?: return
        runCatching {
            val viewRootImpl = invokeNoArg(view, "getViewRootImpl") ?: return@runCatching
            val windowBinder = windowBinder(viewRootImpl) ?: return@runCatching
            val lock = field(windowManagerService, "mGlobalLock") ?: windowManagerService

            val intType = Int::class.javaPrimitiveType ?: return@runCatching
            val booleanType = Boolean::class.javaPrimitiveType ?: return@runCatching

            synchronized(lock) {
                @Suppress("UNCHECKED_CAST")
                val windowMap = field(windowManagerService, "mWindowMap") as? Map<IBinder, Any>
                    ?: return@runCatching
                val windowState = windowMap[windowBinder] ?: return@runCatching
                val token = field(windowState, "mToken") ?: return@runCatching
                val parent = invokeNoArg(token, "getParent") ?: return@runCatching
                val windowContainerClass = findClass(token.javaClass, "WindowContainer")
                    ?: return@runCatching
                val positionChildAt = findMethod(
                    parent.javaClass,
                    "positionChildAt",
                    intType,
                    windowContainerClass,
                    booleanType
                ) ?: return@runCatching
                positionChildAt.isAccessible = true
                positionChildAt.invoke(parent, POSITION_TOP, token, false)

                val displayContent = invokeNoArg(windowState, "getDisplayContent")
                    ?: field(windowState, "mDisplayContent")
                    ?: return@runCatching
                val assignWindowLayers = findMethod(
                    displayContent.javaClass,
                    "assignWindowLayers",
                    booleanType
                ) ?: return@runCatching
                assignWindowLayers.isAccessible = true
                assignWindowLayers.invoke(displayContent, true)
            }
            Slog.d(TAG, "bringToFront: ${window.getFreeformId()}")
        }.onFailure {
            if (!failureLogged) {
                failureLogged = true
                Slog.w(TAG, "bringToFront unavailable on this WindowManager build", it)
            }
        }
    }

    /**
     * Resolves the real WindowManagerService object. WindowManagerInternal is a LocalServices
     * facade (a non-static inner class of WMS), and the IWindowManager binder also resolves to
     * WMS when queried inside system_server. Either route gives the object owning mWindowMap.
     */
    private fun resolveWindowManagerService(window: FreeformWindow): Any? {
        window.windowManagerInt?.let { internal ->
            val owner = field(internal, "this\$0")
            if (owner != null && field(owner, "mWindowMap") != null) return owner
        }
        val binder = SystemServiceHolder.windowManager
        return if (binder != null && field(binder, "mWindowMap") != null) binder else null
    }

    private fun windowBinder(viewRootImpl: Any): IBinder? {
        val window = field(viewRootImpl, "mWindow") ?: return null
        return (window as? IInterface)?.asBinder() ?: window as? IBinder
    }

    private fun field(target: Any, name: String): Any? {
        var clazz: Class<*>? = target.javaClass
        while (clazz != null) {
            try {
                val field = clazz.getDeclaredField(name)
                field.isAccessible = true
                return field.get(target)
            } catch (_: NoSuchFieldException) {
                clazz = clazz.superclass
            }
        }
        return null
    }

    private fun invokeNoArg(target: Any, name: String): Any? {
        var clazz: Class<*>? = target.javaClass
        while (clazz != null) {
            try {
                val method = clazz.getDeclaredMethod(name)
                method.isAccessible = true
                return method.invoke(target)
            } catch (_: NoSuchMethodException) {
                clazz = clazz.superclass
            }
        }
        return null
    }

    private fun findClass(start: Class<*>, simpleName: String): Class<*>? {
        var clazz: Class<*>? = start
        while (clazz != null) {
            if (clazz.simpleName == simpleName) return clazz
            clazz = clazz.superclass
        }
        return null
    }

    private fun findMethod(start: Class<*>, name: String, vararg parameterTypes: Class<*>): Method? {
        var clazz: Class<*>? = start
        while (clazz != null) {
            try {
                return clazz.getDeclaredMethod(name, *parameterTypes)
            } catch (_: NoSuchMethodException) {
                clazz = clazz.superclass
            }
        }
        return null
    }
}
