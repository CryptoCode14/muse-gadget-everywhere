package ai.muse.gadgeteverywhere

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

class GadgetApplication : Application(), Application.ActivityLifecycleCallbacks {
    companion object {
        @Volatile var visibleActivity = WeakReference<Activity>(null)
        val startedMs: Long = System.currentTimeMillis()
    }
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
        // Record crash class only (messages can embed params/tokens),
        // then chain to the platform handler. Diagnostics shows it.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Health.recordCrash(this, error.javaClass.simpleName)
            previous?.uncaughtException(thread, error)
        }
    }
    override fun onActivityResumed(activity: Activity) { visibleActivity = WeakReference(activity) }
    override fun onActivityPaused(activity: Activity) {
        if (visibleActivity.get() === activity) visibleActivity.clear()
    }
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 2GB panel: shed cache files under pressure, never user data.
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            try { cacheDir.listFiles()?.forEach { if (it.isFile) it.delete() } }
            catch (_: Exception) {}
        }
    }
}
