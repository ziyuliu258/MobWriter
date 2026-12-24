package dev.mobwriter.app.platform

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary

private const val GWLP_WNDPROC = -4

private const val WM_SIZE = 0x0005
private const val WM_NCDESTROY = 0x0082
private const val WM_NCCALCSIZE = 0x0083
private const val WM_NCHITTEST = 0x0084
private const val WM_NCMOUSEMOVE = 0x00A0
private const val WM_NCLBUTTONDOWN = 0x00A1
private const val WM_NCLBUTTONUP = 0x00A2
private const val WM_NCLBUTTONDBLCLK = 0x00A3
private const val WM_PARENTNOTIFY = 0x0210
private const val WM_NCMOUSELEAVE = 0x02A2
private const val WM_CREATE = 0x0001

private const val HTTRANSPARENT = -1
private const val HTCLIENT = 1
private const val HTCAPTION = 2
private const val HTMAXBUTTON = 9
private const val HTTOP = 12
private const val HTTOPLEFT = 13
private const val HTTOPRIGHT = 14

private const val SIZE_RESTORED = 0
private const val SIZE_MAXIMIZED = 2
private const val SW_MAXIMIZE = 3
private const val SW_RESTORE = 9
private const val SM_CYSIZEFRAME = 33
private const val SM_CXPADDEDBORDER = 92
private const val TME_LEAVE = 0x00000002
private const val TME_NONCLIENT = 0x00000010

private const val SWP_NOSIZE = 0x0001
private const val SWP_NOMOVE = 0x0002
private const val SWP_NOZORDER = 0x0004
private const val SWP_NOACTIVATE = 0x0010
private const val SWP_FRAMECHANGED = 0x0020
private const val SWP_ASYNCWINDOWPOS = 0x4000

/** 只声明用到的几个函数，名字就是 user32 里的导出名。 */
internal interface FrameUser32 : StdCallLibrary {
    fun GetWindowLongPtrW(hWnd: HWND, index: Int): Pointer?
    fun SetWindowLongPtrW(hWnd: HWND, index: Int, procedure: WinUser.WindowProc): Pointer?
    fun SetWindowLongPtrW(hWnd: HWND, index: Int, procedure: Pointer): Pointer?
    fun CallWindowProcW(previous: Pointer, hWnd: HWND, message: Int, wParam: WPARAM, lParam: LPARAM): LRESULT
    fun GetDpiForWindow(hWnd: HWND): Int
    fun GetSystemMetricsForDpi(index: Int, dpi: Int): Int
    fun IsZoomed(hWnd: HWND): Boolean
    fun ScreenToClient(hWnd: HWND, point: POINT): Boolean
    fun GetClientRect(hWnd: HWND, rect: RECT): Boolean
    fun SetWindowPos(hWnd: HWND, after: HWND?, x: Int, y: Int, width: Int, height: Int, flags: Int): Boolean
    fun ShowWindow(hWnd: HWND, command: Int): Boolean
    fun EnumChildWindows(parent: HWND, callback: WinUser.WNDENUMPROC, data: Pointer?): Boolean
    fun TrackMouseEvent(event: TrackMouseEventData): Boolean
}

@Structure.FieldOrder("cbSize", "dwFlags", "hwndTrack", "dwHoverTime")
internal class TrackMouseEventData : Structure() {
    @JvmField var cbSize: Int = 0
    @JvmField var dwFlags: Int = 0
    @JvmField var hwndTrack: HWND? = null
    @JvmField var dwHoverTime: Int = 0
}

/** 标题栏里一个按钮占的位置，客户区物理像素。 */
data class FrameArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    internal fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
}

/**
 * 保留系统窗口样式（贴靠布局、阴影、最大化动画都还在），只把标题栏那一条并进客户区：
 * 子类化窗口过程，改 `WM_NCCALCSIZE` 和 `WM_NCHITTEST`，其余消息原样交给原来的窗口过程。
 *
 * 回调对象挂在这个实例上，调用方要一直拿着它。
 */
class WindowsFrame private constructor(private val user32: FrameUser32, private val window: HWND) {
    /** 鼠标停在最大化按钮上。那一格归系统管，Compose 收不到指针事件。 */
    var maximizeHovered by mutableStateOf(false)
        private set
    var maximized by mutableStateOf(false)
        private set

    @Volatile private var titleHeight = 0
    @Volatile private var maximizeArea: FrameArea? = null
    @Volatile private var clientAreas: List<FrameArea> = emptyList()

    private var previous: Pointer? = null
    private val children = HashMap<Pointer, Pair<Pointer, WinUser.WindowProc>>()

    /** 界面每次量完标题栏报一次。[maximize] 交给系统处理，[others] 里的按钮仍由界面自己点。 */
    fun update(titleBarHeightPx: Int, maximize: FrameArea?, others: List<FrameArea>) {
        titleHeight = titleBarHeightPx
        maximizeArea = maximize
        clientAreas = others
        attachChildren()
    }

    private val frameProcedure = object : WinUser.WindowProc {
        override fun callback(hwnd: HWND, uMsg: Int, wParam: WPARAM, lParam: LPARAM): LRESULT {
            val original = previous ?: return LRESULT(0)
            return try {
                handleFrame(original, hwnd, uMsg, wParam, lParam)
            } catch (_: Throwable) {
                user32.CallWindowProcW(original, hwnd, uMsg, wParam, lParam)
            }
        }
    }

    private fun handleFrame(original: Pointer, hwnd: HWND, message: Int, wParam: WPARAM, lParam: LPARAM): LRESULT {
        fun forward(): LRESULT = user32.CallWindowProcW(original, hwnd, message, wParam, lParam)
        return when (message) {
            WM_NCCALCSIZE -> {
                if (wParam.toInt() == 0) return forward()
                // NCCALCSIZE_PARAMS 开头就是 rgrc[0]，偏移 4 是它的 top。
                val parameters = Pointer(lParam.toLong())
                val top = parameters.getInt(4)
                forward()
                // 左、右、下沿用系统算的边框，只把上边放回去；最大化时系统让窗口超出屏幕一圈，补回来。
                parameters.setInt(4, if (user32.IsZoomed(hwnd)) top + resizeBorder() else top)
                LRESULT(0)
            }
            WM_NCHITTEST -> {
                val system = forward()
                if (system.toInt() != HTCLIENT) system else LRESULT(hit(lParam).toLong())
            }
            WM_NCMOUSEMOVE -> {
                val over = wParam.toInt() == HTMAXBUTTON
                maximizeHovered = over
                if (over) trackLeave(hwnd)
                forward()
            }
            WM_NCMOUSELEAVE -> {
                maximizeHovered = false
                forward()
            }
            // 默认处理会在旧位置画出经典样式的按钮，这里自己接。
            WM_NCLBUTTONDOWN, WM_NCLBUTTONDBLCLK ->
                if (wParam.toInt() == HTMAXBUTTON) LRESULT(0) else forward()
            WM_NCLBUTTONUP ->
                if (wParam.toInt() == HTMAXBUTTON) {
                    user32.ShowWindow(hwnd, if (user32.IsZoomed(hwnd)) SW_RESTORE else SW_MAXIMIZE)
                    LRESULT(0)
                } else {
                    forward()
                }
            WM_SIZE -> {
                val kind = wParam.toInt()
                if (kind == SIZE_MAXIMIZED || kind == SIZE_RESTORED) maximized = kind == SIZE_MAXIMIZED
                forward()
            }
            WM_PARENTNOTIFY -> {
                val result = forward()
                if ((wParam.toInt() and 0xFFFF) == WM_CREATE) attachChildren()
                result
            }
            WM_NCDESTROY -> {
                user32.SetWindowLongPtrW(hwnd, GWLP_WNDPROC, original)
                forward()
            }
            else -> forward()
        }
    }

    /** 消息先到最里层的画布子窗口：标题区和上边框让它「透过去」，父窗口才能回答。 */
    private fun childProcedure(original: Pointer): WinUser.WindowProc = object : WinUser.WindowProc {
        override fun callback(hwnd: HWND, uMsg: Int, wParam: WPARAM, lParam: LPARAM): LRESULT {
            try {
                if (uMsg == WM_NCHITTEST && hit(lParam) != HTCLIENT) return LRESULT(HTTRANSPARENT.toLong())
                if (uMsg == WM_NCDESTROY) user32.SetWindowLongPtrW(hwnd, GWLP_WNDPROC, original)
            } catch (_: Throwable) {
                // 判断不了就按普通客户区处理。
            }
            return user32.CallWindowProcW(original, hwnd, uMsg, wParam, lParam)
        }
    }

    private fun hit(lParam: LPARAM): Int {
        val packed = lParam.toLong()
        val point = POINT((packed and 0xFFFF).toShort().toInt(), ((packed shr 16) and 0xFFFF).toShort().toInt())
        if (!user32.ScreenToClient(window, point)) return HTCLIENT
        val x = point.x
        val y = point.y
        if (!user32.IsZoomed(window)) {
            val border = resizeBorder()
            if (y >= 0 && y < border) {
                val client = RECT()
                user32.GetClientRect(window, client)
                return when {
                    x < border -> HTTOPLEFT
                    x >= client.right - border -> HTTOPRIGHT
                    else -> HTTOP
                }
            }
        }
        if (y < 0 || y >= titleHeight) return HTCLIENT
        if (maximizeArea?.contains(x, y) == true) return HTMAXBUTTON
        if (clientAreas.any { it.contains(x, y) }) return HTCLIENT
        return HTCAPTION
    }

    /** 按窗口所在显示器的缩放算。 */
    private fun resizeBorder(): Int {
        val dpi = user32.GetDpiForWindow(window)
        return user32.GetSystemMetricsForDpi(SM_CYSIZEFRAME, dpi) + user32.GetSystemMetricsForDpi(SM_CXPADDEDBORDER, dpi)
    }

    private fun trackLeave(hwnd: HWND) {
        val event = TrackMouseEventData()
        event.cbSize = event.size()
        event.dwFlags = TME_LEAVE or TME_NONCLIENT
        event.hwndTrack = hwnd
        user32.TrackMouseEvent(event)
    }

    @Synchronized
    private fun attachChildren() {
        user32.EnumChildWindows(
            window,
            object : WinUser.WNDENUMPROC {
                override fun callback(hWnd: HWND, data: Pointer?): Boolean {
                    val key = hWnd.pointer
                    if (key !in children) {
                        val original = user32.GetWindowLongPtrW(hWnd, GWLP_WNDPROC)
                        if (original != null) {
                            val procedure = childProcedure(original)
                            children[key] = original to procedure
                            user32.SetWindowLongPtrW(hWnd, GWLP_WNDPROC, procedure)
                        }
                    }
                    return true
                }
            },
            null,
        )
    }

    private fun install() {
        // 先记下原来的窗口过程再替换：新过程一装上就可能收到消息。
        val original = checkNotNull(user32.GetWindowLongPtrW(window, GWLP_WNDPROC))
        previous = original
        try {
            checkNotNull(user32.SetWindowLongPtrW(window, GWLP_WNDPROC, frameProcedure))
            maximized = user32.IsZoomed(window)
            attachChildren()
            // 让系统按新的规则重算一次边框。
            check(
                user32.SetWindowPos(
                    window, null, 0, 0, 0, 0,
                    SWP_NOSIZE or SWP_NOMOVE or SWP_NOZORDER or SWP_NOACTIVATE or SWP_FRAMECHANGED or SWP_ASYNCWINDOWPOS,
                ),
            )
        } catch (error: Throwable) {
            user32.SetWindowLongPtrW(window, GWLP_WNDPROC, original)
            throw error
        }
    }

    companion object {
        /** [window] 要已经显示出来。不是 Windows 或任何一步失败都返回 null，窗口保持系统标题栏。 */
        fun install(window: java.awt.Window): WindowsFrame? {
            if (desktopOs != DesktopOs.Windows) return null
            return try {
                val user32 = Native.load("user32", FrameUser32::class.java)
                val handle = HWND(Native.getWindowPointer(window))
                // 老系统没有这两个按缩放取值的函数，在接管之前就会抛出来。
                user32.GetSystemMetricsForDpi(SM_CYSIZEFRAME, user32.GetDpiForWindow(handle))
                WindowsFrame(user32, handle).also { it.install() }
            } catch (_: Throwable) {
                null
            }
        }
    }
}
