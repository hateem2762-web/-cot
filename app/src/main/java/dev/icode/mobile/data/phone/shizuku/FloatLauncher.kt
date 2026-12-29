package dev.icode.mobile.data.phone.shizuku

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Intent
import androidx.annotation.Keep
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess

/**
 * Run by the shell through `app_process`, not inside iCode: opens an app in a freeform window that
 * stays on top, so touching the screen outside it does not send it behind. `am start` has no option
 * for "always on top", and only the system and holders of its status bar permission (the shell) may
 * ask for it. Prints OK, or why not.
 */
@Keep
object FloatLauncher {
    private const val FREEFORM = 5
    private const val CURRENT_USER = -2

    @Keep
    @JvmStatic
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun main(args: Array<String>) {
        val answer = try {
            val component = requireNotNull(ComponentName.unflattenFromString(args[0])) { "no such component" }
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().toBundle().apply {
                putInt("android.activity.windowingMode", FREEFORM)
                putBoolean("android.activity.alwaysOnTop", true)
            }
            val manager = Class.forName("android.app.ActivityManager").getDeclaredMethod("getService").invoke(null)!!
            val start = manager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 11 }
            val code = start.invoke(manager, null, "com.android.shell", intent, null, null, null, 0, 0, null, options, CURRENT_USER) as Int
            if (code >= 0) "OK" else "start refused with code $code"
        } catch (failed: InvocationTargetException) {
            failed.targetException.toString()
        } catch (failed: Throwable) {
            failed.toString()
        }
        println(answer.take(300))
        exitProcess(0)
    }
}
