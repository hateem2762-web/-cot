package dev.icode.mobile.data.phone

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.icode.mobile.data.phone.shizuku.ShizukuShell
import dev.icode.mobile.domain.phone.PhoneBounds
import dev.icode.mobile.domain.phone.PhoneException
import dev.icode.mobile.domain.phone.PhoneRefusals
import dev.icode.mobile.domain.phone.ShizukuState
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The small screen (off by default): an app runs on a virtual display of its own, made by the Shizuku
 * shell, and is shown in a floating window, so what the user is watching stays where it is. While it is
 * open, the assistant reads and operates that display only.
 */
internal object PhoneSmallScreen {
    const val WIDTH = 720
    const val HEIGHT = 1280
    private const val DPI = 320

    class Open(
        val displayId: Int,
        val component: String,
        private val view: TextureView,
        private val shizuku: ShizukuShell,
        private val own: String,
    ) {
        val packageName: String get() = component.substringBefore('/')

        /** The shell's `input` aimed at this display; refused for the packages only the user may operate. */
        suspend fun input(arguments: String): Boolean {
            if (PhoneRefusals.isSensitivePackage(packageName, null, own)) return false
            return shizuku.input("-d $displayId $arguments")
        }

        /** A place on the small display as the place on the main screen where the window shows it. */
        suspend fun onMain(bounds: PhoneBounds): PhoneBounds = withContext(Dispatchers.Main) {
            val at = IntArray(2).also(view::getLocationOnScreen)
            fun x(value: Int) = at[0] + value * view.width / WIDTH
            fun y(value: Int) = at[1] + value * view.height / HEIGHT
            PhoneBounds(x(bounds.left), y(bounds.top), x(bounds.right), y(bounds.bottom))
        }

        suspend fun picture(): Bitmap? = withContext(Dispatchers.Main) { view.getBitmap(WIDTH, HEIGHT) }
    }

    @Volatile var current: Open? = null
        private set

    private var closer: (() -> Unit)? = null

    fun close() {
        closer?.invoke()
    }

    /** Starts [component] on the small screen, making the window first if there is none. */
    suspend fun open(service: AccessibilityService, shizuku: ShizukuShell, own: String, component: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) throw PhoneException("The small screen needs Android 13 or newer")
        if (shizuku.state() != ShizukuState.Ready) throw PhoneException("The small screen needs Shizuku running and allowed for iCode")
        val open = current?.let { Open(it.displayId, component, viewOf!!, shizuku, own) } ?: create(service, shizuku, own, component)
        // NEW_TASK | MULTIPLE_TASK: a copy of the app that is already on the main screen stays there.
        val started = shizuku.run("am start --display ${open.displayId} -f 0x18000000 -n '$component'")
        if (started?.ok != true || started.text.contains("Error:") || started.error.contains("Exception")) {
            val why = started?.error?.ifBlank { started.text }.orEmpty().take(300)
            close()
            fail(service, "This phone did not open the app on the small screen: $why. $COLOR_OS_HINT")
        }
        current = open
    }

    private var viewOf: TextureView? = null

    /** Set when the display is iCode's own rather than the shell's. */
    private var ownDisplay: VirtualDisplay? = null
    private const val OWN_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

    private const val COLOR_OS_HINT =
        "On Oppo, OnePlus or Realme, turn on \"Disable permission monitoring\" in Developer options, then restart Shizuku."

    /** Shows [message] to the user as it is, too: the assistant retells errors in its own words. */
    private suspend fun fail(context: android.content.Context, message: String): Nothing {
        withContext(Dispatchers.Main) { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
        throw PhoneException(message)
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private suspend fun create(service: AccessibilityService, shizuku: ShizukuShell, own: String, component: String): Open {
        val surfaceReady = CompletableDeferred<Surface>()
        val scope = MainScope()
        val view = withContext(Dispatchers.Main) {
            val manager = service.getSystemService(WindowManager::class.java)
            var metrics = service.resources.displayMetrics
            // Sized by the short side, and never taller than most of the screen: a full-screen video turns it sideways.
            fun heightNow() = minOf(
                (minOf(metrics.widthPixels, metrics.heightPixels) * 0.55f).toInt() * HEIGHT / WIDTH,
                (metrics.heightPixels * 0.75f).toInt(),
            )
            val height = heightNow()
            val width = height * WIDTH / HEIGHT
            val params = WindowManager.LayoutParams(
                width,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = metrics.widthPixels - width
                y = metrics.heightPixels / 8
            }
            val root = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.BLACK)
                setPadding(4, 4, 4, 4)
            }
            fun button(label: String) = TextView(service).apply {
                text = label
                textSize = 18f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(32, 12, 32, 12)
            }
            val bar = LinearLayout(service)
            val back = button("‹")
            val handle = button("≡")
            val closeButton = button("✕")
            bar.addView(back)
            bar.addView(handle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            bar.addView(closeButton)
            val screen = TextureView(service)
            root.addView(bar)
            root.addView(screen, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height))

            back.setOnClickListener { scope.launch { current?.input("keyevent 4") } }

            var grabX = 0f
            var grabY = 0f
            handle.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { grabX = event.rawX - params.x; grabY = event.rawY - params.y }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = (event.rawX - grabX).toInt()
                        params.y = (event.rawY - grabY).toInt()
                        if (root.isAttachedToWindow) manager.updateViewLayout(root, params)
                    }
                }
                true
            }

            // The user's own finger: a tap, a swipe or a hold, sent on to the small display.
            var downX = 0
            var downY = 0
            var downAt = 0L
            val slop = ViewConfiguration.get(service).scaledTouchSlop
            screen.setOnTouchListener { v, event ->
                val x = (event.x * WIDTH / v.width).toInt().coerceIn(0, WIDTH - 1)
                val y = (event.y * HEIGHT / v.height).toInt().coerceIn(0, HEIGHT - 1)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = x; downY = y; downAt = SystemClock.uptimeMillis() }
                    MotionEvent.ACTION_UP -> {
                        val took = SystemClock.uptimeMillis() - downAt
                        val still = abs(x - downX) <= slop && abs(y - downY) <= slop
                        val command = if (still && took < 400) "tap $x $y" else "swipe $downX $downY $x $y ${took.coerceIn(80, 2000)}"
                        scope.launch { current?.input(command) }
                    }
                }
                true
            }

            screen.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) {
                    texture.setDefaultBufferSize(WIDTH, HEIGHT)
                    surfaceReady.complete(Surface(texture))
                }

                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) = texture.setDefaultBufferSize(WIDTH, HEIGHT)

                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    close()
                    return true
                }

                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
            }

            // Turning the phone resizes the window and keeps it on the screen.
            val turned = object : ComponentCallbacks {
                override fun onConfigurationChanged(config: Configuration) {
                    metrics = service.resources.displayMetrics
                    val tall = heightNow()
                    params.width = tall * WIDTH / HEIGHT
                    screen.layoutParams = screen.layoutParams.apply { this.height = tall }
                    params.x = params.x.coerceIn(0, (metrics.widthPixels - params.width).coerceAtLeast(0))
                    params.y = params.y.coerceIn(0, (metrics.heightPixels - tall).coerceAtLeast(0) / 2)
                    if (root.isAttachedToWindow) manager.updateViewLayout(root, params)
                }

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = Unit
            }
            service.registerComponentCallbacks(turned)

            closer = {
                closer = null
                service.unregisterComponentCallbacks(turned)
                val id = current?.displayId
                current = null
                viewOf = null
                val mine = ownDisplay
                ownDisplay = null
                mine?.release()
                scope.launch {
                    if (mine == null) id?.let { shizuku.releaseDisplay(it) }
                    runCatching { manager.removeViewImmediate(root) }
                }
            }
            closeButton.setOnClickListener { close() }
            manager.addView(root, params)
            screen
        }
        val surface = withTimeoutOrNull(3_000L) { surfaceReady.await() }
        // First the shell's own, trusted display. Where its service does not start (some Oppo, Transsion and
        // Xiaomi builds), iCode makes the display itself: the shell can still open apps on it and touch it.
        val made = surface?.let { shizuku.createDisplay(it, WIDTH, HEIGHT, DPI) }
        var id = made?.first ?: -1
        var why = when {
            surface == null -> "the floating window got no drawing surface"
            made == null -> "Shizuku's shell service did not start"
            else -> made.second
        }
        if (id < 0 && surface != null) {
            runCatching {
                service.getSystemService(DisplayManager::class.java)
                    .createVirtualDisplay("iCode small screen", WIDTH, HEIGHT, DPI, surface, OWN_FLAGS)
            }.onSuccess { display ->
                ownDisplay = display
                id = display?.display?.displayId ?: -1
            }.onFailure { why = "$why; ${it.toString().take(200)}" }
        }
        if (id < 0) {
            withContext(Dispatchers.Main) { close() }
            fail(service, "This phone did not make a second screen: $why. $COLOR_OS_HINT")
        }
        viewOf = view
        return Open(id, component, view, shizuku, own).also { current = it }
    }
}
