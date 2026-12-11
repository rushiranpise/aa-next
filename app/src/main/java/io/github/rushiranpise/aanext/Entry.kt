package io.github.rushiranpise.aanext

import android.annotation.SuppressLint
import android.app.AndroidAppHelper
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.os.PatternMatcher
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.os.UserHandle
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import de.robv.android.xposed.callbacks.XCallback
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import java.lang.reflect.Modifier
import java.util.concurrent.Executor
import java.util.function.Consumer

// Class and member names are the obfuscated ones from Android Auto 18.3 and change between versions (18.2 names in
// comments are the previous anchors)
class Entry : IXposedHookLoadPackage {
    private lateinit var prefs: SharedPreferences
    private lateinit var cl: ClassLoader
    private lateinit var dex: Dex

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == SYSTEM_FRAMEWORK) {
            if (Prefs.on(XSharedPreferences(BuildConfig.APPLICATION_ID, Prefs.FILE), Prefs.MICROG)) {
                safely("system access") { hookSystemAccess(lpparam.classLoader) }
            }
            return
        }
        if (lpparam.packageName != GEARHEAD) return
        cl = lpparam.classLoader
        dex = Dex(
            lpparam.appInfo?.sourceDir?.let { File(it) },
            lpparam.appInfo?.dataDir?.let { File(it, "cache") },
            cl,
        )
        prefs = loadPrefs()
        log("loaded into ${lpparam.processName}")

        safely("flags") { hookFlags() }
        safely("spotify car app") { hideSpotifyCarAppService() }
        safely("phone screen") { hookPhoneScreen() }
        if (lpparam.processName.endsWith(":provider")) safely("report", track = false) { reportLoaded() }
        safely("phone screen on USB changes") { keepPhoneScreenOnUsbChanges() }
        if (Prefs.on(prefs, Prefs.NO_LOCKOUTS)) safely("lockouts") { hookDrivingStatus() } else Status.off("lockouts")
        if (Prefs.on(prefs, Prefs.NO_FORCED_APPS)) safely("forced apps") { hookForcedApps() } else Status.off("forced apps")
        if (Prefs.on(prefs, Prefs.ANY_CAR_APP)) safely("app allowlist") { hookAppAllowlist() } else Status.off("app allowlist")
        if (Prefs.on(prefs, Prefs.NO_TELEMETRY)) safely("telemetry binds") { hookTelemetryBinds() } else Status.off("telemetry binds")
        if (Prefs.on(prefs, Prefs.MICROG)) safely("microG") { hookMicroG() } else Status.off("microG")
        if (Prefs.on(prefs, Prefs.ANY_APP_LAUNCHER)) {
            safely("launcher tabs") { hookLauncherTabs() }
            safely("phone app rail") { keepRailBesidePhoneApps() }
            safely("media app launches") { hookMediaAppLaunches() }
        } else {
            Status.off("launcher tabs")
            Status.off("phone app rail")
            Status.off("media app launches")
        }
        val scale = prefs.getInt(Prefs.PHONE_APP_SCALE, 100)
        if (scale != 100) safely("phone app size") { hookPhoneAppDensity(scale) } else Status.off("phone app size")
        val pinned = prefs.getString(Prefs.PINNED_APPS, "").orEmpty().split(',').filter { it.isNotEmpty() }
        if (pinned.isNotEmpty()) safely("pinned apps") { hookPinnedApps(pinned) } else Status.off("pinned apps")
        // Phone apps need the same open-app tracking as recents even when the recents button is off: the rail's
        // own recents slot is what makes an opened phone app show in the taskbar next to the native car apps.
        // Recents needs that tracking for its own list too, but on its own it leaves Android Auto's layout alone
        if (onlyOpenApps() || Prefs.on(prefs, Prefs.RECENTS) || Prefs.on(prefs, Prefs.ANY_APP_LAUNCHER)) safely("open apps") {
            trackOpenApps()
            if (onlyOpenApps()) dashboardShowsOnlyOpenApps()
        } else Status.off("open apps")
        if (Prefs.on(prefs, Prefs.ANY_APP_LAUNCHER)) safely("phone app taskbar") { railShowsPhoneApps() } else Status.off("phone app taskbar")
        if (Prefs.on(prefs, Prefs.START_ON_LAUNCHER)) safely("start on launcher") { hookStartOnLauncher() } else Status.off("start on launcher")
        if (Prefs.on(prefs, Prefs.RECENTS)) safely("recents") { hookRecents() } else Status.off("recents")
        if (Prefs.on(prefs, Prefs.LIGHTER)) safely("frame rate") { hookFrameRate() } else Status.off("frame rate")
        val resolution = prefs.getString(Prefs.VIDEO_RESOLUTION, "").orEmpty()
        if (resolution.isNotEmpty()) safely("resolution") { hookResolution(resolution) } else Status.off("resolution")
        if (Prefs.on(prefs, Prefs.HIDE_NEWS_WEATHER)) safely("assistant tiles") { hookAssistantTiles() } else Status.off("assistant tiles")
        safely("default apps") { hookDefaultApps() }
        if (Prefs.on(prefs, Prefs.MUTE_NOTIFICATIONS)) safely("notifications") { hookNotifications() } else Status.off("notifications")
        // The dex index is only needed while hooks are being installed
        safely("dex", track = false) { dex.close() }
        reportStatus(lpparam.processName)
    }

    // --- Structural resolution -------------------------------------------------------------
    // Names below are hints only. A hint is accepted only when its shape matches, and a renamed
    // class is found again through DexKit from kept types and log strings. Exactly one usable match
    // is required, so a reused or stale name can never point a hook at an unrelated class.

    private fun sigMatches(m: Method, returnType: Class<*>?, params: List<Class<*>>): Boolean =
        m.parameterTypes.contentEquals(params.toTypedArray()) &&
            (returnType == null || m.returnType == returnType || returnType.isAssignableFrom(m.returnType))

    private fun methodBySig(c: Class<*>, hint: String?, returnType: Class<*>? = null, vararg params: Class<*>): Method? {
        val all = c.declaredMethods.filter { sigMatches(it, returnType, params.toList()) }
        // R8 leaves many targets package-private (for example kmm.c), and Method.invoke from the module
        // package is refused unless the method is made accessible first
        return (all.firstOrNull { it.name == hint } ?: all.singleOrNull())?.also { it.isAccessible = true }
    }

    private fun hierarchyMethods(c: Class<*>): List<Method> {
        val out = ArrayList<Method>()
        var at: Class<*>? = c
        while (at != null && at != Any::class.java) {
            out.addAll(at.declaredMethods)
            at = at.superclass
        }
        return out
    }

    private fun methodBySigIn(c: Class<*>, hint: String?, returnType: Class<*>? = null, vararg params: Class<*>): Method? {
        val all = hierarchyMethods(c).filter { sigMatches(it, returnType, params.toList()) }
        return all.firstOrNull { it.name == hint } ?: all.singleOrNull()
    }

    private fun methodBySigOn(target: Any, hint: String?, returnType: Class<*>? = null, vararg params: Class<*>): Method? {
        val all = hierarchyMethods(target.javaClass).filter { sigMatches(it, returnType, params.toList()) }
        return all.firstOrNull { it.name == hint } ?: all.singleOrNull()
    }

    private fun invokeBySig(target: Any, hint: String?, returnType: Class<*>? = null, params: List<Class<*>> = emptyList(), vararg args: Any?): Any? {
        val m = methodBySigOn(target, hint, returnType, *params.toTypedArray())
            ?: error("no ${hint ?: "method"}(${params.joinToString { it.name }}) on ${target.javaClass.name}")
        m.isAccessible = true
        return try {
            m.invoke(target, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    private fun invokeStaticBySig(c: Class<*>, hint: String?, returnType: Class<*>? = null, params: List<Class<*>> = emptyList(), vararg args: Any?): Any? {
        val statics = c.declaredMethods.filter { Modifier.isStatic(it.modifiers) && sigMatches(it, returnType, params) }
        val m = statics.firstOrNull { it.name == hint } ?: statics.singleOrNull()
            ?: error("no static ${hint ?: "method"} on ${c.name}")
        m.isAccessible = true
        return try {
            m.invoke(null, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    private fun fieldsIn(c: Class<*>): List<Field> {
        val out = ArrayList<Field>()
        var at: Class<*>? = c
        while (at != null && at != Any::class.java) {
            out.addAll(at.declaredFields)
            at = at.superclass
        }
        return out
    }

    private fun fieldByHint(c: Class<*>, hint: String?, type: Class<*>? = null, predicate: (Field) -> Boolean = { true }): Field? {
        val all = fieldsIn(c).filter { predicate(it) && (type == null || it.type == type || type.isAssignableFrom(it.type)) }
        val f = all.firstOrNull { it.name == hint } ?: all.singleOrNull() ?: return null
        f.isAccessible = true
        return f
    }

    private fun fieldValue(obj: Any, hint: String?, type: Class<*>? = null): Any? =
        fieldByHint(obj.javaClass, hint, type)?.get(obj)

    private fun setFieldValue(obj: Any, hint: String?, type: Class<*>?, value: Any?) {
        val f = fieldByHint(obj.javaClass, hint, type) ?: error("no field ${hint ?: ""} on ${obj.javaClass.name}")
        f.set(obj, value)
    }

    private fun intFieldValue(obj: Any, hint: String?): Int =
        fieldByHint(obj.javaClass, hint, Int::class.javaPrimitiveType)?.getInt(obj) ?: error("no int field on ${obj.javaClass.name}")

    private fun enumCall(obj: Any, hint: String): Enum<*>? {
        val methods = hierarchyMethods(obj.javaClass).filter {
            it.parameterCount == 0 && it.returnType.isEnum && !Modifier.isStatic(it.modifiers)
        }
        val m = methods.firstOrNull { it.name == hint } ?: methods.singleOrNull() ?: return null
        m.isAccessible = true
        return try {
            m.invoke(obj) as? Enum<*>
        } catch (_: Throwable) {
            null
        }
    }

    private fun enumConstant(c: Class<*>, hint: String?, ordinal: Int): Any {
        val constants = c.enumConstants ?: error("${c.name} is not an enum")
        val expected = constants.getOrNull(ordinal) ?: error("no constant $ordinal on ${c.name}")
        if (hint != null && runCatching { XposedHelpers.getStaticObjectField(c, hint) }.getOrNull() === expected) return expected
        return expected
    }

    private fun isFragment(c: Class<*>): Boolean {
        var at: Class<*>? = c
        while (at != null && at != Any::class.java) {
            if (at.name == "android.support.v4.app.Fragment" || at.name == "androidx.fragment.app.Fragment") return true
            at = at.superclass
        }
        return false
    }

    // The launcher category enum (oli): seven constants, each carrying its public int id.
    private var categoryCls: Class<*>? = null
    private fun categoryClass(): Class<*> = categoryCls ?: dex.clazzFiltered("app.category", "oli", accept = { c ->
        c.isEnum && c.enumConstants?.size == 7 &&
            c.declaredFields.any { !Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
    }) { usingEqStrings("PHONE_MEDIA") }?.also { categoryCls = it } ?: error("no app category enum")

    // An app entry (oll): built from a component and a category, exposes its component by a no-arg
    // method, and carries the category in a field.
    private var appEntryCls: Class<*>? = null
    private fun appEntryClass(): Class<*> = appEntryCls ?: dex.clazzFiltered("app.entry", "oll", accept = { c ->
        val cat = categoryClass()
        val bool = Boolean::class.javaPrimitiveType!!
        c.declaredConstructors.any {
            it.parameterCount == 5 && it.parameterTypes[0] == ComponentName::class.java &&
                it.parameterTypes[1] == cat && it.parameterTypes[2] == bool && it.parameterTypes[3] == bool && it.parameterTypes[4] == bool
        } && c.declaredMethods.any { it.parameterCount == 0 && it.returnType == ComponentName::class.java } &&
            c.declaredFields.any { it.type == cat }
    }) { usingEqStrings("ProjectionApp(appKey=") }?.also { appEntryCls = it } ?: error("no app entry class")

    // The launcher item base (omh): abstract, holds the app entry, and leaves the click to subclasses.
    private var launcherItemBaseCls: Class<*>? = null
    private fun launcherItemBaseClass(): Class<*> = launcherItemBaseCls ?: dex.clazzFiltered("launcher.item.base", "omh", accept = { c ->
        Modifier.isAbstract(c.modifiers) && c.declaredFields.any { it.type == appEntryClass() } &&
            c.declaredMethods.any { Modifier.isAbstract(it.modifiers) && it.parameterCount == 0 && it.returnType == Void.TYPE }
    }) { usingEqStrings("{AppKey: %s}") }?.also { launcherItemBaseCls = it } ?: error("no launcher item base class")

    // The launcher item (olx): built from an entry, icon, label and version code, and from an entry by
    // Android Auto's own factory.
    private var appLauncherItemCls: Class<*>? = null
    private fun appLauncherItemClass(): Class<*> = appLauncherItemCls ?: dex.clazzFiltered("launcher.item", "olx", accept = { c ->
        val entry = appEntryClass()
        val icon = XposedHelpers.findClassIfExists("com.google.android.apps.auto.components.graphics.icon.GhIcon", cl)
        c.superclass == launcherItemBaseClass() &&
            c.declaredConstructors.any {
                it.parameterCount == 4 && it.parameterTypes[0] == entry && it.parameterTypes[1] == icon &&
                    it.parameterTypes[2] == String::class.java && it.parameterTypes[3] == Int::class.javaPrimitiveType
            } && c.declaredMethods.any {
                Modifier.isStatic(it.modifiers) && it.parameterCount == 1 && it.parameterTypes[0] == entry && it.returnType == c
            }
    }) { usingEqStrings("GH.AppLauncherItem") }?.also { appLauncherItemCls = it } ?: error("no app launcher item class")

    // An item with its notification badge (omi).
    private var withStatusCls: Class<*>? = null
    private fun withStatusClass(): Class<*> = withStatusCls ?: dex.clazzFiltered("launcher.item.status", "omi", accept = { c ->
        c.declaredConstructors.any {
            it.parameterCount == 2 && it.parameterTypes[0] == launcherItemBaseClass() &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType
        }
    }) { usingEqStrings("AppLauncherItemWithStatus(") }?.also { withStatusCls = it } ?: error("no launcher item-with-status class")

    // The launcher tabs model (olu): builds each tab's grid from a list, keyed by a tab-id string field.
    private var launcherTabsCls: Class<*>? = null
    private fun launcherTabsClass(): Class<*> = launcherTabsCls ?: dex.clazzFiltered("launcher.tabs", "olu", accept = { c ->
        c.declaredMethods.any { it.parameterCount == 1 && it.parameterTypes[0] == List::class.java && it.returnType != Void.TYPE } &&
            c.declaredFields.count { !Modifier.isStatic(it.modifiers) && it.type == String::class.java } == 1
    }) { usingEqStrings("ALL_PHONE_APPS_ID") }?.also { launcherTabsCls = it } ?: error("no launcher tabs class")

    // Car activity options (sou): the bundle Android Auto starts activities with, keyed by the
    // CarActivityOptions extra names and carrying the launch region.
    private var carOptionsCls: Class<*>? = null
    private fun carOptionsClass(): Class<*> = carOptionsCls ?: dex.clazzFiltered("car.options", "sou", accept = { c ->
        c.declaredFields.any { it.type.name == CAR_REGION_ID } &&
            c.declaredFields.any { it.type == String::class.java } &&
            c.declaredConstructors.any { it.parameterCount == 1 && it.parameterTypes[0] == Bundle::class.java }
    }) { usingEqStrings("com.google.android.gms.car.CarActivityOptions.packageName") }?.also { carOptionsCls = it } ?: error("no car activity options class")

    // The projection context (okm): Android Auto's startCarActivity entry point and its singleton.
    private var projectionContextCls: Class<*>? = null
    private fun projectionContextClass(): Class<*> = projectionContextCls ?: dex.clazzFiltered("projection.context", "okm", accept = { c ->
        val opts = carOptionsClass()
        c.declaredMethods.any { Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == c } &&
            c.declaredMethods.any {
                it.parameterCount == 2 && it.parameterTypes[0] == Intent::class.java && it.parameterTypes[1] == opts && it.returnType == Void.TYPE
            }
    }) {
        usingEqStrings("GH.ProjectionContext")
        addMethod { paramTypes(Intent::class.java, carOptionsClass()); returnType(Void::class.javaPrimitiveType!!) }
    }?.also { projectionContextCls = it } ?: error("no projection context class")

    // The activity tracker (okl): records the app showing in each car region.
    private var activityTrackerCls: Class<*>? = null
    private fun activityTrackerClass(): Class<*> = activityTrackerCls ?: dex.clazzFiltered("activity.tracker", "okl", accept = { c ->
        val region = XposedHelpers.findClass(CAR_REGION_ID, cl)
        c.declaredMethods.any { Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == c } &&
            c.declaredMethods.any {
                it.parameterCount == 3 && it.parameterTypes[0] == region &&
                    it.parameterTypes[1] == appEntryClass() && it.parameterTypes[2] == Long::class.javaPrimitiveType && it.returnType == Void.TYPE
            }
    }) {
        usingEqStrings("GH.ActivityTracker")
        addMethod {
            paramTypes(XposedHelpers.findClass(CAR_REGION_ID, cl), appEntryClass(), Long::class.javaPrimitiveType!!)
            returnType(Void::class.javaPrimitiveType!!)
        }
    }?.also { activityTrackerCls = it } ?: error("no activity tracker class")

    // The car activity base (qte): every car screen is one, with Android Auto's CSL.CarActivity tag.
    private var carActivityCls: Class<*>? = null
    private fun carActivityClass(): Class<*> = carActivityCls ?: dex.clazzFiltered("car.activity", "qte", accept = { c ->
        c.declaredMethods.any {
            it.name == "onCreateView" && it.parameterCount == 3 && it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == Context::class.java && it.parameterTypes[2] == android.util.AttributeSet::class.java && it.returnType == View::class.java
        } && c.declaredMethods.any { it.parameterCount == 1 && it.parameterTypes[0] == Bundle::class.java && it.returnType == Void.TYPE }
    }) { usingEqStrings("CSL.CarActivity") }?.also { carActivityCls = it } ?: error("no car activity base class")

    // The HVAC car activity the recents screen borrows. Its manifest service (a kept name) returns it
    // from getCarActivity(), so the host is found without guessing between the several subclasses.
    private var recentsHostCls: Class<*>? = null
    private fun recentsHostClass(): Class<*> = recentsHostCls ?: run {
        val service = XposedHelpers.findClass("com.google.android.apps.auto.components.hvac.HvacCarActivityService", cl)
        val getter = service.declaredMethods.firstOrNull {
            !Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == Class::class.java
        } ?: error("no car activity getter on ${service.name}")
        val derived = runCatching {
            getter.invoke(XposedHelpers.newInstance(service)) as? Class<*>
        }.getOrNull()
        val host = derived ?: XposedHelpers.findClassIfExists("nar", cl)
        if (host == null || host.superclass != carActivityClass()) error("no HVAC car activity")
        host.also { recentsHostCls = it }
    }

    // The car activity host (soq): a ContextWrapper that inflates car views and takes new intents.
    private var carHostCls: Class<*>? = null
    private fun carHostClass(): Class<*> = carHostCls ?: dex.clazzFiltered("car.host", "soq", accept = { c ->
        c.superclass?.name == "android.content.ContextWrapper" &&
            c.interfaces.any { it.name == "android.view.LayoutInflater\$Factory" } &&
            c.declaredMethods.any { it.parameterCount == 1 && it.parameterTypes[0] == Intent::class.java && it.returnType == Void.TYPE } &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == Intent::class.java }
    }) { usingEqStrings("CarActivityHost#getRegionId does not exit. Using primary car region id as fallback.") }?.also { carHostCls = it } ?: error("no car host class")

    // The view rail fragment (phm): holds the rail widget and creates the view rail's buttons.
    private var railFragmentCls: Class<*>? = null
    private fun railFragmentClass(): Class<*> = railFragmentCls ?: dex.clazzFiltered("rail.fragment", "phm", accept = { c ->
        isFragment(c) && c.declaredMethods.any {
            it.name == "onViewCreated" && it.parameterCount == 2 && it.parameterTypes[0] == View::class.java && it.parameterTypes[1] == Bundle::class.java
        } && c.declaredFields.any { it.type.name.endsWith("RailWidgetView") }
    }) { usingEqStrings("GH.GhRailFrg") }?.also { railFragmentCls = it } ?: error("no rail fragment class")

    // The rail model (phc): holds the lazy recents holder among its state holders. Its lazy field is
    // the only non-final interface-typed field whose interface has a no-arg value getter.
    private var railModelCls: Class<*>? = null
    private fun railModelClass(): Class<*> = railModelCls ?: dex.clazzFiltered("rail.model", "phc", accept = { c ->
        c.declaredFields.any { f ->
            !Modifier.isFinal(f.modifiers) && f.type.isInterface &&
                f.type.declaredMethods.any { it.parameterCount == 0 && it.returnType == Any::class.java }
        }
    }) { usingEqStrings("GH.RailHotseatLD") }?.also { railModelCls = it } ?: error("no rail model class")

    // The Compose rail base fragment (pfd): a Fragment with Android Auto's CompRailBaseFrag tag.
    private var composeRailCls: Class<*>? = null
    private fun composeRailClass(): Class<*> = composeRailCls ?: dex.clazzFiltered("rail.compose", "pfd", accept = { isFragment(it) }) {
        usingEqStrings("GH.CompRailBaseFrag")
    }?.also { composeRailCls = it } ?: error("no compose rail class")

    // The rail's hotseat click listener (owg): a synthetic View.OnClickListener switching on its
    // int case field, tagged by the current hotseat item debug string.
    private var hotseatClickerCls: Class<*>? = null
    private fun hotseatClickerClass(): Class<*> = hotseatClickerCls ?: dex.clazzFiltered("rail.clicker", "owg", accept = { c ->
        c.interfaces.any { it.name == "android.view.View\$OnClickListener" } &&
            c.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType } &&
            c.declaredMethods.any {
                it.name == "onClick" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == View::class.java && it.returnType == Void.TYPE
            }
    }) { usingEqStrings("currentHotseatItem") }?.also { hotseatClickerCls = it } ?: error("no hotseat click listener class")

    // The car screen (kbe): abstract, built for a component in a car region, with its ANR monitor.
    private var carScreenCls: Class<*>? = null
    private fun carScreenClass(): Class<*> = carScreenCls ?: dex.clazzFiltered("car.screen", "kbe", accept = { c ->
        val region = XposedHelpers.findClass(CAR_REGION_ID, cl)
        Modifier.isAbstract(c.modifiers) &&
            c.declaredConstructors.any { it.parameterTypes.any { p -> p == ComponentName::class.java } && it.parameterTypes.any { p -> p == region } } &&
            c.declaredFields.any { it.type.name == "android.os.HandlerThread" }
    }) {
        usingEqStrings("CAR.CAM")
        addMethod {
            paramTypes(XposedHelpers.findClass("com.google.android.gms.car.CarActivityLayoutParams", cl), java.util.UUID::class.java)
            returnType(Void::class.javaPrimitiveType!!)
        }
    }?.also { carScreenCls = it } ?: error("no car screen class")

    // The car activities manager (kca): the screen class's first constructor argument.
    private var carActivitiesCls: Class<*>? = null
    private fun carActivitiesClass(): Class<*> = carActivitiesCls ?: carScreenClass().declaredConstructors
        .firstOrNull { it.parameterTypes.any { p -> p == ComponentName::class.java } }?.parameterTypes?.firstOrNull()
        ?.also { carActivitiesCls = it } ?: error("no car activities class")

    // A media browser connection (nhh): bound to a component with a bundle, holding that component.
    private var mediaConnectionCls: Class<*>? = null
    private fun mediaConnectionClass(): Class<*> = mediaConnectionCls ?: dex.clazzFiltered("music.connection", "nhh", accept = { c ->
        c.declaredConstructors.any {
            it.parameterCount == 3 && it.parameterTypes[0] == Context::class.java &&
                it.parameterTypes[1] == ComponentName::class.java && it.parameterTypes[2] == Bundle::class.java
        } && c.declaredFields.any { it.type == ComponentName::class.java } &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == Void.TYPE }
    }) { usingEqStrings("GH.MediaBCConnection") }?.also { mediaConnectionCls = it } ?: error("no music connection class")

    // The media connection state enum (nig): six named states, including the disconnected and
    // reconnecting ones AA Next substitutes.
    private var musicStatusCls: Class<*>? = null
    private fun musicStatusClass(): Class<*> = musicStatusCls ?: dex.clazzFiltered("music.status", "nig", accept = { c ->
        c.isEnum && c.enumConstants?.size == 6
    }) { usingEqStrings("DISCONNECTED_OUT_OF_CONNECTION_LIFECYCLE") }?.also { musicStatusCls = it } ?: error("no music status enum")

    // The non-connected media state builder (nhe): takes a status and returns a state object.
    private var musicStateCls: Class<*>? = null
    private fun musicStateClass(): Class<*> = musicStateCls ?: dex.clazzFiltered("music.state", "nhe", accept = { c ->
        val status = musicStatusClass()
        c.declaredMethods.any { Modifier.isStatic(it.modifiers) && it.parameterCount == 1 && it.parameterTypes[0] == status && it.returnType == c }
    }) { usingEqStrings("createNonConnected must take non-CONNECTED status") }?.also { musicStateCls = it } ?: error("no music state class")

    // The app info holder (ojv): component, package manager and cached label.
    private var appInfoCls: Class<*>? = null
    private fun appInfoClass(): Class<*> = appInfoCls ?: dex.clazzFiltered("app.info", "ojv", accept = { c ->
        c.declaredFields.any { it.type == ComponentName::class.java } &&
            c.declaredFields.any { it.type == PackageManager::class.java } &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == String::class.java }
    }) { usingEqStrings("GH.AppInfo") }?.also { appInfoCls = it } ?: error("no app info class")

    // The required-package checker (ued): one required package per instance, a(Context) answers 1 OK,
    // 2 outdated and 3 missing.
    private var forcedCheckerCls: Class<*>? = null
    private fun forcedCheckerClass(): Class<*> = forcedCheckerCls ?: dex.clazzFiltered("forced.apps.checker", "ued", accept = { c ->
        c.declaredFields.any { it.type == String::class.java } &&
            c.declaredMethods.any { it.parameterCount == 1 && it.parameterTypes[0] == Context::class.java && it.returnType == Int::class.javaPrimitiveType }
    }) { usingEqStrings("Package %s: installed ver=%d minimum required ver=%d") }?.also { forcedCheckerCls = it } ?: error("no forced apps checker class")

    // The Google-app check (ljj): a static Context -> boolean installed test.
    private var googleAppCls: Class<*>? = null
    private fun googleAppClass(): Class<*> = googleAppCls ?: dex.clazzFiltered("forced.googleapp", "ljj", accept = { c ->
        c.declaredMethods.any {
            Modifier.isStatic(it.modifiers) && it.parameterCount == 1 &&
                it.parameterTypes[0] == Context::class.java && it.returnType == Boolean::class.javaPrimitiveType
        }
    }) {
        usingEqStrings("com.google.android.googlequicksearchbox")
        addMethod { paramTypes(Context::class.java); returnType(Boolean::class.javaPrimitiveType!!) }
    }?.also { googleAppCls = it } ?: error("no google app check class")

    // The category enum the validator uses (snr): ten constants, NATIVE_APP last.
    private var allowlistCategoryCls: Class<*>? = null
    private fun allowlistCategoryClass(): Class<*> = allowlistCategoryCls ?: dex.clazzFiltered("allowlist.category", "snr", accept = { c ->
        c.isEnum && c.enumConstants?.size == 10
    }) { usingEqStrings("NATIVE_APP") }?.also { allowlistCategoryCls = it } ?: error("no allowlist category enum")

    // The manifest verifier (kmm): its (Resources, Integer, String, category) method applies the
    // car XML's <uses> declaration.
    private var allowlistManifestCls: Class<*>? = null
    private fun allowlistManifestClass(): Class<*> = allowlistManifestCls ?: dex.clazzFiltered("allowlist.manifest", "kmm", accept = { c ->
        val category = allowlistCategoryClass()
        c.declaredMethods.any {
            it.parameterCount == 4 && it.parameterTypes[0] == android.content.res.Resources::class.java &&
                it.parameterTypes[1] == Integer::class.java && it.parameterTypes[2] == String::class.java &&
                it.parameterTypes[3] == category && it.returnType == Boolean::class.javaPrimitiveType
        }
    }) { usingEqStrings("Skip meta-data checks; OEM application type [%s]") }?.also { allowlistManifestCls = it } ?: error("no manifest verifier class")

    // The validator (kmx): holds the manifest verifier and DENIED-logs every refusal.
    private var allowlistValidatorCls: Class<*>? = null
    private fun allowlistValidatorClass(): Class<*> = allowlistValidatorCls ?: dex.clazzFiltered("allowlist.validator", "kmx", accept = { c ->
        val category = allowlistCategoryClass()
        c.declaredFields.any { it.type == allowlistManifestClass() } &&
            c.declaredMethods.any {
                it.parameterCount == 4 && it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == category && it.parameterTypes[2] == Boolean::class.javaPrimitiveType &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }
    }) {
        usingEqStrings("Package DENIED; null package name")
        addMethod { paramCount(4); returnType(Boolean::class.javaPrimitiveType!!) }
    }?.also { allowlistValidatorCls = it } ?: error("no app validator class")

    // The Google-signature check (szs): a Context+uid method caching its answer per uid in a
    // SparseArray and answering boolean.
    private var signatureCheckCls: Class<*>? = null
    private fun signatureCheckClass(): Class<*> = signatureCheckCls ?: dex.clazzFiltered("microg.signature", "szs", accept = { c ->
        c.declaredFields.any { it.type == android.util.SparseArray::class.java } &&
            c.declaredMethods.any {
                it.parameterCount == 2 && it.parameterTypes[0] == Context::class.java &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType && it.returnType == Boolean::class.javaPrimitiveType
            }
    }) {
        addFieldForType(android.util.SparseArray::class.java)
        addMethod { paramTypes(Context::class.java, Int::class.javaPrimitiveType!!); returnType(Boolean::class.javaPrimitiveType!!) }
    }?.also { signatureCheckCls = it } ?: error("no Google signature check")

    // The dashboard window controller (oqk): show(Z, animation params), tagged GH.DashWinController.
    private var dashboardCls: Class<*>? = null
    private fun dashboardClass(): Class<*> = dashboardCls ?: dex.clazzFiltered("dashboard.controller", "oqk", accept = { c ->
        c.declaredMethods.any {
            it.parameterCount == 2 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                it.parameterTypes[1].name == ANIMATION_PARAMS && it.returnType == Void.TYPE
        }
    }) {
        usingEqStrings("GH.DashWinController")
        addMethod {
            paramTypes(Boolean::class.javaPrimitiveType!!, XposedHelpers.findClass(ANIMATION_PARAMS, cl))
            returnType(Void::class.javaPrimitiveType!!)
        }
    }?.also { dashboardCls = it } ?: error("no dashboard controller class")

    // The phone-app density calculator (kxc): DrawingSpec -> int.
    private var densityCls: Class<*>? = null
    private fun densityClass(): Class<*> = densityCls ?: dex.clazzFiltered("phone.density", "kxc", accept = { c ->
        val spec = XposedHelpers.findClass("com.google.android.gms.car.DrawingSpec", cl)
        c.declaredMethods.any {
            Modifier.isStatic(it.modifiers) && it.parameterCount == 2 &&
                it.parameterTypes[0] == spec && it.returnType == Int::class.javaPrimitiveType
        }
    }) {
        usingEqStrings("settings_native_app_dpi")
        addMethod {
            paramTypes(XposedHelpers.findClass("com.google.android.gms.car.DrawingSpec", cl), null)
            returnType(Int::class.javaPrimitiveType!!)
        }
    }?.also { densityCls = it } ?: error("no phone app density class")

    // The Assistant tile factory (olz): a static (spx, boolean) -> immutable list method, tagged
    // GH.AssistantAction.
    private var assistantCls: Class<*>? = null
    private fun assistantClass(): Class<*> = assistantCls ?: dex.clazzFiltered("assistant.tiles", "olz", accept = { c ->
        c.declaredFields.any { it.type == ComponentName::class.java } &&
            c.declaredMethods.any {
                Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == SharedPreferences::class.java
            } && c.declaredMethods.any {
                Modifier.isStatic(it.modifiers) && it.parameterCount == 2 &&
                    it.parameterTypes[1] == Boolean::class.javaPrimitiveType && List::class.java.isAssignableFrom(it.returnType)
            }
    }) { usingEqStrings("GH.AssistantAction") }?.also { assistantCls = it } ?: error("no assistant tile class")

    // The default app manager (sgw): answers the default component per category, twice over.
    private var defaultAppManagerCls: Class<*>? = null
    private fun defaultAppManagerClass(): Class<*> = defaultAppManagerCls ?: dex.clazzFiltered("default.apps", "sgw", accept = { c ->
        val cat = categoryClass()
        c.declaredMethods.count {
            Modifier.isPublic(it.modifiers) && it.parameterCount == 1 && it.parameterTypes[0] == cat && it.returnType == ComponentName::class.java
        } == 2
    }) {
        usingEqStrings("GH.DefaultAppManager")
        addMethod { paramTypes(categoryClass()); returnType(ComponentName::class.java) }
    }?.also { defaultAppManagerCls = it } ?: error("no default app manager class")

    // The stream item manager (sid): posts a notification item into the centre's list.
    private var streamManagerCls: Class<*>? = null
    private fun streamManagerClass(): Class<*> = streamManagerCls ?: dex.clazzFiltered("stream.manager", "sid", accept = { c ->
        c.declaredFields.any { it.type == List::class.java } &&
            c.declaredMethods.any {
                it.parameterCount == 2 && it.parameterTypes[1] == Boolean::class.javaPrimitiveType && it.returnType == Void.TYPE
            }
    }) {
        usingEqStrings("GH.StreamItemManager")
        addMethod { paramCount(2); returnType(Void::class.javaPrimitiveType!!) }
    }?.also { streamManagerCls = it } ?: error("no stream manager class")

    // The map region provider (old): a fallback navigation component and an Intent, with state.
    private var mapRegionCls: Class<*>? = null
    private fun mapRegionClass(): Class<*> = mapRegionCls ?: dex.clazzFiltered("region.map", "old", accept = { c ->
        c.declaredFields.any { it.type == Boolean::class.javaPrimitiveType } &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == ComponentName::class.java } &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == Intent::class.java }
    }) { usingEqStrings("No fallback navigation app installed.") }?.also { mapRegionCls = it } ?: error("no map region class")

    // The app region provider (olg): the region provider with no state of its own.
    private var appRegionCls: Class<*>? = null
    private fun appRegionClass(): Class<*> = appRegionCls ?: dex.clazzFiltered("region.app", "olg", accept = { c ->
        c.declaredFields.isEmpty() &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == ComponentName::class.java } &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == Intent::class.java }
    }) {
        addMethod { paramCount(0); returnType(Intent::class.java) }
        addMethod { paramCount(0); returnType(ComponentName::class.java) }
    }?.also { appRegionCls = it } ?: error("no app region class")

    // The autoplay decision supplier (nkc): reads autoplay_on_start and caches its decision.
    private var autoplayCls: Class<*>? = null
    private fun autoplayClass(): Class<*> = autoplayCls ?: dex.clazzFiltered("autoplay", "nkc", accept = { c ->
        java.util.function.Supplier::class.java.isAssignableFrom(c) &&
            c.declaredFields.any { it.type == SharedPreferences::class.java } &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == Any::class.java }
    }) { usingEqStrings("Computing autoplay trigger decision") }?.also { autoplayCls = it } ?: error("no autoplay class")

    // The autoplay verdict enum (njx): five constants; the last is "user opted out".
    private var autoplayVerdictCls: Class<*>? = null
    private fun autoplayVerdictClass(): Class<*> = autoplayVerdictCls ?: dex.clazzFiltered("autoplay.verdict", "njx", accept = { c ->
        c.isEnum && c.enumConstants?.size == 5 &&
            c.declaredMethods.any { it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType }
    }) { usingEqStrings("NO_AUTOPLAY_USER_OPTED_OUT") }?.also { autoplayVerdictCls = it } ?: error("no autoplay verdict enum")

    // Every Phenotype flag is read through one handle base class (xgr in 18.2, xub in 18.3.165004), whose b
    // field holds the flag name: ev() reads it, ew(Context) reads it with a context, and the typed handles
    // (boolean, long, double) resolve through it too. The class name changes with every build, but it is the
    // one class that logs "Invalid Phenotype flag value for flag ".
    private fun hookFlags() {
        val overrides = flagOverrides()
        val allowAll = if (Prefs.on(prefs, Prefs.ANY_APP_LAUNCHER)) setOf(PHONE_APPS_FILTER) else emptySet()
        if (overrides.isEmpty() && allowAll.isEmpty()) {
            Status.off("flags", "No overrides set")
            return
        }
        flagNames = overrides.keys + allowAll
        val hook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val name = flagName(param.thisObject) ?: return
                if (name in allowAll) {
                    allowAllFilter(param.result)?.let {
                        param.result = it
                        logOnce("flag: $name = allow all apps")
                    }
                    return
                }
                val value = overrides[name] ?: return
                convert(param.result, value)?.let {
                    param.result = it
                    logOnce("flag: $name = $value")
                }
            }
        }
        // The accept check is what tells a reused class name from the real one: the handle keeps its flag name in
        // a non-static String field and exposes both generic getters, ev() and ew(Context). 18.3.165004 reused
        // xfj for a Long supplier that still has one no-arg Object method, so a single getter is not enough
        val holder = dex.clazz("flags", "yce", accept = { c ->
            c.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type == String::class.java } &&
                c.declaredMethods.count { m ->
                    Modifier.isPublic(m.modifiers) && !Modifier.isStatic(m.modifiers) &&
                        m.returnType == Any::class.java &&
                        (m.parameterCount == 0 || (m.parameterCount == 1 && m.parameterTypes[0] == Context::class.java))
                } >= 2
        }) {
            usingEqStrings(PHENOTYPE_INVALID_FLAG)
        } ?: error("no flag handle class")
        var getters = 0
        for (method in holder.declaredMethods) {
            // Public: the getters implement the flag interfaces, so they are public, while the class's
            // own helper that also returns Object (e in 18.2) is protected and overridden per flag
            if (method.returnType != Any::class.java || !Modifier.isPublic(method.modifiers)) continue
            if (Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) continue
            if (method.parameterCount > 1) continue
            if (method.parameterCount == 1 && method.parameterTypes[0] != Context::class.java) continue
            XposedBridge.hookMethod(method, hook)
            getters++
        }
        if (getters == 0) log("flags: ${holder.name} has no getters")
        // The typed handles (boolean, long, double) read through their own m() straight into the value method,
        // which the two getters above never see. In 18.3 that is ey(source, Context, boolean), the one method
        // every read ends up in (18.2: ez(Context)), so overriding its result covers both. It also keeps the
        // overrides alive when the typed-getter query below cannot run.
        val resolver = holder.declaredMethods.firstOrNull {
            it.returnType == Any::class.java && !Modifier.isStatic(it.modifiers) &&
                ((it.parameterCount == 3 && it.parameterTypes[1] == Context::class.java &&
                    it.parameterTypes[2] == Boolean::class.javaPrimitiveType) ||
                    (it.parameterCount == 2 && it.parameterTypes[1] == Context::class.java))
        }
        resolver?.let { XposedBridge.hookMethod(it, hook) }
        // The typed handles cache their value in a volatile field and their l(Context) getter returns that
        // cache without calling ez(). A read before the hook was installed, or a later Phenotype refresh,
        // would keep the stock value, so override those getters too. They are found by signature, not name:
        // one Context argument and a boolean, long, double or string result, on a flag-handle subclass.
        var root: Class<*> = holder
        while (root.superclass != null && root.superclass != Any::class.java) root = root.superclass!!
        val typed = listOf<Class<*>>(
            Boolean::class.javaPrimitiveType!!,
            Long::class.javaPrimitiveType!!,
            Double::class.javaPrimitiveType!!,
            String::class.java,
        ).flatMap { type ->
            dex.methods("flags.typed.${type.simpleName}") {
                returnType(type)
                paramTypes(Context::class.java)
            } + dex.methods("flags.typed.cached.${type.simpleName}") {
                returnType(type)
                paramCount(0)
            }
        }.filter {
            Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) &&
                root.isAssignableFrom(it.declaringClass)
        }
        typed.forEach { XposedBridge.hookMethod(it, hook) }
        log("flags: ${holder.name} overrides ${overrides.size + allowAll.size} flags through $getters getters, " +
            (resolver?.let { "${it.name} " } ?: "") + "and ${typed.size} typed getters")
        Status.installed("flags", "${overrides.size + allowAll.size} flags overridden")
    }

    // The package list flag's value is Android Auto's own proto for it, so an allow-all answer is built from
    // the type of the value being replaced: the two int fields are the proto's has-bits and its mode (b and
    // c in 18.2), and the consumer checks the mode against the allow-all value. Reading the type off the
    // value keeps the class name out of it, which a rename changes (acrw is a different class in 18.2.664604)
    private var allowAllProto: Any? = null
    private fun allowAllFilter(value: Any?): Any? {
        allowAllProto?.let { return it }
        val cls = value?.javaClass ?: return null
        val ints = cls.declaredFields.filter { it.type == Int::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers) }
        if (ints.size < 2) {
            log("flags: ${cls.name} is not the package filter")
            return null
        }
        return try {
            XposedHelpers.newInstance(cls).also { filter ->
                XposedHelpers.setIntField(filter, ints[0].name, 1)
                XposedHelpers.setIntField(filter, ints[1].name, FILTER_ALLOW_ALL)
                allowAllProto = filter
            }
        } catch (t: Throwable) {
            log("flags: no allow-all filter: $t")
            null
        }
    }

    // The flag name is the handle's String field that reads Container__flag (b in 18.2); the other one is
    // the Phenotype package the flag comes from. The field keeps its own name across builds, so it is
    // resolved once, from the first handle whose name is one of the flags being overridden. The Field
    // itself is kept, not its name: the typed handles (xhd, xgx) shadow it with fields of other types, so
    // looking it up by name from the handle would find those instead
    private var flagNameField: Field? = null
    private var flagNames: Set<String> = emptySet()
    private fun flagName(flag: Any): String? {
        val field = flagNameField ?: run {
            val fields = ArrayList<Pair<Field, String>>()
            var at: Class<*>? = flag.javaClass
            while (at != null && at != Any::class.java) {
                for (f in at.declaredFields) {
                    if (f.type != String::class.java || Modifier.isStatic(f.modifiers)) continue
                    val value = try {
                        f.isAccessible = true
                        f.get(flag) as? String
                    } catch (t: Throwable) {
                        null
                    } ?: continue
                    fields.add(f to value)
                }
                at = at.superclass
            }
            (fields.firstOrNull { it.second in flagNames } ?: fields.firstOrNull { it.second.contains("__") })
                ?.first?.also {
                    flagNameField = it
                    logOnce("flags: reading names from ${it.declaringClass.simpleName}.${it.name}")
                }
        } ?: return null
        return try {
            field.get(flag) as? String
        } catch (t: Throwable) {
            null
        }
    }

    private fun flagOverrides(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        if (Prefs.on(prefs, Prefs.NO_TELEMETRY)) map.putAll(NO_TELEMETRY_FLAGS)
        if (Prefs.on(prefs, Prefs.LIGHTER)) map.putAll(LIGHTER_FLAGS)
        // Always parked also moves Android Auto's own speed test, so a speed that reaches a path the sensor and the
        // fusion hook don't cover still counts as parked (the speed hack from AndroidAutoX and AA Tweaker)
        if (Prefs.on(prefs, Prefs.NO_LOCKOUTS)) map.putAll(LOCKOUT_FLAGS)
        // Heads-up notifications stay Android Auto's 8 seconds unless the user picked longer
        val notificationTimeout = prefs.getInt(Prefs.NOTIFICATION_TIMEOUT, Prefs.NOTIFICATION_TIMEOUT_DEFAULT)
        if (notificationTimeout != Prefs.NOTIFICATION_TIMEOUT_DEFAULT) {
            map["SystemUi__hun_default_heads_up_timeout_ms"] = notificationTimeout.toString()
            map["SystemUi__media_hun_in_rail_widget_timeout_ms"] = notificationTimeout.toString()
        }
        // Google's hidden "Phone Apps" launcher tab (codename Cradle), which runs phone apps natively on the car
        // screen. Its package filter is replaced in hookFlags, since the default only lets through a few games
        if (Prefs.on(prefs, Prefs.ANY_APP_LAUNCHER)) map["CradleFeature__all_app_launcher_enabled"] = "true"
        // Start on launcher needs the canonical layout, where an app on its own fills the screen and the dashboard
        // (map + cards) only shows on demand. Wide screens otherwise get the widescreen layout, whose app area always
        // stops at the dashboard column. Android Auto picks widescreen from this width (1240dp by default) up.
        if (onlyOpenApps()) map["SystemUi__widescreen_breakpoint_dp"] = "1000000"
        // The user's own overrides come last so they win over the presets
        prefs.getString(Prefs.FLAGS, "").orEmpty().lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
            .forEach { map[it.substringBefore('=').trim()] = it.substringAfter('=').trim() }
        // Google's own switch for running without Maps and the Google app
        if (Prefs.on(prefs, Prefs.NO_FORCED_APPS)) map["SystemUi__allow_missing_core_apps"] = "true"
        if (Prefs.on(prefs, Prefs.CUSTOM_TILE)) {
            map["UxPrototype__enabled"] = "true"
            prefs.getString(Prefs.CUSTOM_TILE_URL, "").orEmpty().takeIf { it.isNotBlank() }
                ?.let { map["UxPrototype__url"] = it }
        }
        return map
    }

    private fun convert(original: Any?, value: String): Any? = when (original) {
        is Boolean -> value.toBooleanStrictOrNull()
        is Long -> value.toLongOrNull()
        is Double -> value.toDoubleOrNull()
        is String -> value
        else -> null
    }

    // Two separate checks must all say "not driving" to keep typing and lists unlocked: the car's driving status
    // sensor (a bitmask, 0 = unrestricted) and the parked/moving guess from real speed and gear. Each is installed
    // on its own: the parcel hook is the one that survives renames, so the name-based hooks must not be able to stop
    // it from being installed
    private fun hookDrivingStatus() {
        safely("driving status: parcels") { hookDrivingStatusParcels() }
        safely("driving status: sensor") { hookDrivingStatusSensor() }
        safely("driving status: parked fusion") { hookParkedFusion() }
    }

    // The car reports driving status as sensor 11, a bitmask where 0 means unrestricted.
    // It enters the :car process through jix (the sensor manager builds each event) and leaves it through jiu/rwc
    // (the client binders), and is rebuilt from its proto in :projection through rwf (upstream, 664604), while jik
    // serves the client calls. Zeroing the status byte on every path unlocks every process; each hook stands alone
    // because the classes live in different processes.
    private fun hookDrivingStatusSensor() {
        val sensorEvent = XposedHelpers.findClass("com.google.android.gms.car.CarSensorEvent", cl)
        // The public int field is the sensor type, the public byte[] the payload (the other int is the
        // parcel format version), selected by type and access flag rather than by a renameable name
        val ints = sensorEvent.declaredFields.filter { it.type == Int::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers) }
        val type = ints.firstOrNull { Modifier.isPublic(it.modifiers) } ?: ints.getOrNull(1) ?: error("no sensor type field")
        val payload = sensorEvent.declaredFields.filter { it.type == ByteArray::class.java && !Modifier.isStatic(it.modifiers) }
        val payloadField = payload.firstOrNull { Modifier.isPublic(it.modifiers) } ?: payload.singleOrNull()
            ?: error("no sensor payload field")
        type.isAccessible = true
        payloadField.isAccessible = true
        fun zeroStatus(event: Any?) {
            event ?: return
            if (type.getInt(event) != SENSOR_DRIVING_STATUS) return
            val bytes = payloadField.get(event) as? ByteArray ?: return
            if (bytes.isNotEmpty()) bytes[0] = 0
        }
        val sent = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                zeroStatus(param.args[0])
            }
        }
        // Events handed to a registered client, the last point before they are marshalled to it. The
        // classes that log "sensor update while client is already released" are found by that string,
        // not by their reused names.
        val senders = dex.methods("sensor.senders") {
            declaredClass { usingEqStrings("sensor update while client is already released") }
            paramTypes("com.google.android.gms.car.CarSensorEvent")
            returnType("void")
        }
        if (senders.isEmpty()) error("no driving status client senders")
        for (method in senders) XposedBridge.hookMethod(method, sent)
        log("driving status: ${senders.size} client senders by dex")
        // Events built from a sensor type: the :car manager and the :projection proto rebuild both end
        // in an int -> CarSensorEvent method, whichever classes they are renamed to.
        val builders = dex.methods("sensor.builders") {
            paramTypes("int")
            returnType("com.google.android.gms.car.CarSensorEvent")
        }
        if (builders.isEmpty()) error("no driving status event builders")
        val built = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.args[0] == SENSOR_DRIVING_STATUS) zeroStatus(param.result)
            }
        }
        for (method in builders) XposedBridge.hookMethod(method, built)
        log("driving status: ${builders.size} event builders by dex")
    }

    // Every event that leaves a process is written to a Parcel first, and CarSensorEvent is a kept GMS
    // class, so its writeToParcel survives the renames that break the three hooks above. The byte is
    // zeroed for the write and put back afterwards, so Android Auto's own copy stays as it was.
    private val savedStatus = ThreadLocal<Int>()
    private fun hookDrivingStatusParcels() {
        val event = XposedHelpers.findClass("com.google.android.gms.car.CarSensorEvent", cl)
        // The public int field is the sensor type, the public byte[] the payload; the other int is the
        // parcel format version, which stays private
        val ints = event.declaredFields.filter { it.type == Int::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers) }
        val type = ints.firstOrNull { Modifier.isPublic(it.modifiers) } ?: ints.getOrNull(1) ?: error("no sensor type field")
        val payloads = event.declaredFields.filter { it.type == ByteArray::class.java && !Modifier.isStatic(it.modifiers) }
        val payloadField = payloads.firstOrNull { Modifier.isPublic(it.modifiers) } ?: payloads.singleOrNull() ?: error("no sensor payload field")
        // The fields are picked by access flag rather than name, so they may be private
        type.isAccessible = true
        payloadField.isAccessible = true
        XposedBridge.hookMethod(event.getDeclaredMethod("writeToParcel", Parcel::class.java, Int::class.javaPrimitiveType), object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (type.getInt(param.thisObject) != SENSOR_DRIVING_STATUS) return
                val payload = payloadField.get(param.thisObject) as? ByteArray ?: return
                if (payload.isEmpty()) return
                savedStatus.set(payload[0].toInt() and 0xFF)
                payload[0] = 0
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val saved: Int? = savedStatus.get()
                if (saved == null) return
                savedStatus.remove()
                (payloadField.get(param.thisObject) as? ByteArray)?.let { if (it.isNotEmpty()) it[0] = saved.toByte() }
            }
        })
        log("driving status: sensor events zeroed on the way out")
    }

    // The fused parking LiveData (mkh in 18.2, mkx in 664604) keeps three public fields: h is the parking state
    // guessed from speed, i whether the keyboard is enabled, j the gear. a() recomputes "parked" from all three,
    // so forcing them right before every recompute keeps it parked. The state is an enum and its first constant
    // is the moving one (mlb.a in 664604); every other constant means parked.
    private fun hookParkedFusion() {
        val fusion = dex.clazzFiltered("parked", "ncs", accept = { c ->
            c.declaredFields.any { !Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && it.type == Boolean::class.javaPrimitiveType } &&
                c.declaredFields.any { !Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && it.type == Int::class.javaPrimitiveType } &&
                c.declaredFields.any { !Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && it.type.isEnum } &&
                c.declaredMethods.any { it.parameterCount == 0 && it.returnType == Void.TYPE }
        }) {
            usingEqStrings(FUSED_PARKING_LOG)
        } ?: error("no parked fusion class")
        val recomputes = fusion.declaredMethods.filter { it.parameterCount == 0 && it.returnType == Void.TYPE }
        val recompute = recomputes.firstOrNull { it.name == "a" } ?: recomputes.singleOrNull()
            ?: error("no parked fusion recompute on ${fusion.name}")
        // h is the only public field that is neither the enabled boolean nor the gear int
        val state = fusion.declaredFields.first { !Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && !it.type.isPrimitive }
        val enabled = fusion.declaredFields.first { !Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && it.type == Boolean::class.javaPrimitiveType }
        val gear = fusion.declaredFields.first { !Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
        val constants = state.type.enumConstants ?: error("${state.type.name} is not an enum")
        val parked = constants.getOrNull(1) ?: error("${state.type.name} has one constant")
        log("driving status: parked fusion ${fusion.name}.${recompute.name}, state ${state.type.name}[1] = $parked")
        XposedBridge.hookMethod(recompute, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                state.set(param.thisObject, parked)
                enabled.setBoolean(param.thisObject, true)
                gear.setInt(param.thisObject, 101) // EnergyProfile.EVCONNECTOR_TYPE_OTHER, a valid "gear" value it treats as parked
            }
        })
    }

    // Setup refuses to project until the Google app, Maps and Speech Services are installed and up to date.
    // twt checks one required package from its "package:version[:class]" string: a(Context) returns 1 when OK,
    // 2 when outdated and 3 when missing (or optional). Its twu subclass checks the beta package and the
    // gearhead self-check itself, so only plain twt instances are forced. Without the Google app Android Auto
    // also hides every messaging app: ldt.c (installed-and-enabled check for the Google app, asked by the
    // messaging gates) forces them kept. Maps can't be hidden in the launcher customisation like other apps;
    // that check is still unmapped. (18.2: try and lab.)
    private fun hookForcedApps() {
        val checker = forcedCheckerClass()
        val check = methodBySig(checker, "a", Int::class.javaPrimitiveType, Context::class.java)
            ?: error("no package check method on ${checker.name}")
        val ok = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                // The beta/gearhead subclass overrides the check and enforces its own version, so leave it alone
                if (param.thisObject.javaClass != checker) return
                param.result = 1
            }
        }
        XposedBridge.hookMethod(check, ok)
        // Without the Google app Android Auto hides every messaging app; keep them
        val googleApp = googleAppClass()
        val installed = methodBySig(googleApp, "c", Boolean::class.javaPrimitiveType, Context::class.java)
            ?: error("no google app installed method on ${googleApp.name}")
        XposedBridge.hookMethod(installed, XC_MethodReplacement.returnConstant(true))
        log("forced apps: ${checker.name}.${check.name} always ok, ${googleApp.name}.${installed.name} always installed")
    }

    // khx.t(pkg, category, fullCheck, allowedNativeCategories) is where every car app check ends up (the verdict
    // behind khx.q's denied-packages cache): a blocklist, the manifest check (a <uses> for the category in the
    // app's car XML, which kho.a finds and kho.c applies), then Play Store and signature checks. Keep only the
    // manifest check, so sideloaded apps work and undeclared ones stay out. khx.s passes fullCheck for the checks
    // that must enforce it; khx.t's quick checks only ask whether the package is usable. kho is the manifest
    // verifier and sgq is the category enum (NATIVE_APP is sgq.j). (18.2: jxa.v with jws and rtb.)
    private fun hookAppAllowlist() {
        val manifest = allowlistManifestClass()
        val category = allowlistCategoryClass()
        val declaresUses = methodBySig(
            manifest, "c", Boolean::class.javaPrimitiveType,
            android.content.res.Resources::class.java, Integer::class.java, String::class.java, category,
        ) ?: error("no manifest declaration check on ${manifest.name}")
        val nativeApp = enumConstant(category, "j", (category.enumConstants?.size ?: 1) - 1)
        val validator = allowlistValidatorClass()
        val hook = object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any {
                val pkg = param.args[0] as? String ?: return false
                // The four-argument check only asks whether the package is usable; only the full check
                // enforces the <uses> declaration
                if (param.args[2] != true || param.args[1] === nativeApp) return true
                // The verifier reads the car XML metadata itself and skips OEM/first-party apps, like Android Auto's own check
                val manifestChecker = fieldValue(param.thisObject, "t", manifest) ?: return false
                return try {
                    declaresUses.invoke(manifestChecker, null, null, pkg, param.args[1]) as Boolean
                } catch (_: Throwable) {
                    false
                }
            }
        }
        var hooked = 0
        var hookedName = ""
        for (method in validator.declaredMethods) {
            if (method.parameterCount != 4) continue
            if (method.parameterTypes[0] != String::class.java) continue
            if (method.parameterTypes[1] != category) continue
            if (method.parameterTypes[2] != Boolean::class.javaPrimitiveType) continue
            if (method.returnType != Boolean::class.javaPrimitiveType) continue
            XposedBridge.hookMethod(method, hook)
            hooked++
            hookedName = method.name
        }
        if (hooked == 0) error("no app allowlist method on ${validator.name}")
        log("app allowlist: $hooked checks on ${validator.name}.$hookedName")
    }

    // With the microG switch Android Auto gets everything it would from Play Services from an installed microG app and
    // never reaches Play Services itself. It only gets there through framework calls, all hooked here: service binds,
    // content providers, code loaded with createPackageContext. What microG lacks is refused, as without Play Services.
    private fun hookMicroG() {
        val binds = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val intent = param.args.firstOrNull { it is Intent } as? Intent ?: return
                val context = param.thisObject as Context
                val target = microGPackage(context) ?: return
                if (!redirectGmsIntent(intent, target, context)) {
                    param.result = if (param.method.name == "bindService") false else null
                }
            }
        }
        val code = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args[0] != GMS_PACKAGE) return
                val target = microGPackage(param.thisObject as Context) ?: return
                param.args[0] = target
                logOnce("microG: Play Services code -> $target")
            }
        }
        // Calls go through ContextWrapper (Activity/Service/Application) down to ContextImpl; hooking both is
        // idempotent because a rewritten call no longer names Play Services, so the second hook is a no-op.
        for (klass in listOf("android.content.ContextWrapper", "android.app.ContextImpl")) {
            val c = XposedHelpers.findClass(klass, cl)
            XposedBridge.hookAllMethods(c, "bindService", binds)
            XposedBridge.hookAllMethods(c, "startService", binds)
            XposedBridge.hookAllMethods(c, "startForegroundService", binds)
            XposedBridge.hookAllMethods(c, "createPackageContext", code)
            XposedBridge.hookAllMethods(c, "createPackageContextAsUser", code)
        }

        // Every Play Services and Services Framework authority becomes microG's (com.google.android.gms.phenotype ->
        // app.revanced.android.gms.phenotype). Providers check a Uri's authority, so Uris are rewritten too, in every
        // method that takes one. An authority microG doesn't declare then doesn't exist, as without Play Services.
        val providers = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val resolver = param.thisObject as? ContentResolver
                    ?: XposedHelpers.getObjectField(param.thisObject, "mContentResolver") as ContentResolver
                val context = XposedHelpers.getObjectField(resolver, "mContext") as Context
                val target = microGPackage(context) ?: return
                val args = param.args
                for (i in args.indices) {
                    val uri = args[i] as? Uri ?: continue
                    val moved = microGAuthority(uri.authority ?: continue, target, context) ?: continue
                    args[i] = uri.buildUpon().authority(moved).build()
                }
                if (namesAuthority(param.method as Method)) {
                    microGAuthority(args[0] as String, target, context)?.let { args[0] = it }
                }
            }
        }
        for (c in listOf(ContentResolver::class.java, ContentProviderClient::class.java)) {
            c.declaredMethods
                .filter { !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers) }
                .filter { m -> m.parameterTypes.any { it == Uri::class.java } || namesAuthority(m) }
                .forEach { XposedBridge.hookMethod(it, providers) }
        }

        // sli.b (17.6) was isGooglePlayServicesAvailable; its 18.2 name is unmapped, so clients may see "missing"
        // from Play Services and never ask microG. Pending remap.

        // DynamiteModule.j checks for com.google.android.gms.chimera and it being served by com.google.android.gms,
        // which turns away a renamed microG and makes the car service refuse Android Auto's car screens (CAR.AUTH).
        // Accept microG on the V1 path (f); its loader comes from the createPackageContext hook. h(ClassLoader) is the
        // V2 loader and must not be hooked. (18.2: DynamiteModule.h(Context).)
        XposedHelpers.findAndHookMethod("com.google.android.gms.dynamite.DynamiteModule", cl, "j", Context::class.java, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (microGPackage(param.args[0] as Context) == null) return
                XposedHelpers.setStaticBooleanField(param.method.declaringClass, "f", true)
                XposedHelpers.setStaticObjectField(param.method.declaringClass, "h", true)
                param.result = true
            }
        })

        // Android Auto lets only Google-signed apps such as Maps use its privileged car APIs. The check is a
        // Context+uid method that caches its answer per uid in a SparseArray and answers boolean. microG
        // lacks some keys Google signs its car apps with, so Android Auto refuses Maps ("Wrong signature -
        // go/gearhead-retail-device") and Maps crashes. Accept those keys too. The holder name is reused
        // between builds, so the cache field and the signature find it instead.
        val signatureHolder = signatureCheckClass()
        val signatureCheck = methodBySig(
            signatureHolder, "l", Boolean::class.javaPrimitiveType, Context::class.java, Int::class.javaPrimitiveType!!,
        ) ?: error("no Google signature check method on ${signatureHolder.name}")
        XposedBridge.hookMethod(signatureCheck, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.result != false) return
                val context = param.args[0] as Context
                if (microGPackage(context) == null) return
                val packages = context.packageManager.getPackagesForUid(param.args[1] as Int) ?: return
                if (packages.any { signedWithKeyMicroGMisses(context, it) }) {
                    param.result = true
                    logOnce("microG: uid ${param.args[1]} (${packages.firstOrNull()}) is Google-signed")
                }
            }
        })
    }

    private fun signedWithKeyMicroGMisses(context: Context, pkg: String): Boolean = try {
        // SigningInfo arrived in Android 9; before that the (deprecated) signatures list is all there is
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            val info = context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures.orEmpty()
        }
        val sha1 = java.security.MessageDigest.getInstance("SHA-1")
        signatures.any {
            sha1.digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } in GOOGLE_KEYS_MICROG_MISSES
        }
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    // ContentResolver.call(authority, ...), ContentProviderClient.call(authority, ...) and acquire*(authority)
    private fun namesAuthority(m: Method): Boolean {
        val p = m.parameterTypes
        return p.firstOrNull() == String::class.java &&
            (m.name == "call" && p.size == 4 || m.name.startsWith("acquire") && p.size == 1)
    }

    // Play Services' authority under microG's vendor prefix, or null when it isn't one of Play Services'. Logs each
    // authority once with whether microG serves it.
    private fun microGAuthority(authority: String, target: String, context: Context): String? {
        if (GMS_AUTHORITIES.none { authority == it || authority.startsWith("$it.") }) return null
        val moved = target.removeSuffix(".android.gms") + authority.removePrefix("com.google")
        if (logged.add("provider $authority")) {
            val served = context.packageManager.resolveContentProvider(moved, 0) != null
            log("microG: provider $authority -> ${if (served) moved else "refused (microG has no equivalent)"}")
        }
        return moved
    }

    // Points an intent aimed at Play Services at microG's equivalent service, or returns false when microG has none so
    // the caller refuses it. Every Play Services call is logged once either way, so the log lists everything Android
    // Auto asks Play Services for.
    private fun redirectGmsIntent(intent: Intent, target: String, context: Context): Boolean {
        val comp = intent.component
        if ((comp?.packageName ?: intent.`package`) != GMS_PACKAGE) return true
        val name = comp?.className ?: intent.action
        val pm = context.packageManager
        if (comp != null) {
            // Explicit component (e.g. GetToken): keep the class, swap the package, only if microG declares that class.
            val candidate = ComponentName(target, comp.className)
            if (pm.resolveService(Intent().setComponent(candidate), 0) != null) {
                intent.component = candidate
                logOnce("microG: $name -> $target")
                return true
            }
        } else if (name != null) {
            // Implicit action + setPackage(gms). microG keeps some actions under com.google.android.gms and renames
            // others to its own vendor prefix (com.google -> app.revanced for MicroG-RE), so try the action as-is
            // first, then vendor-renamed, taking whichever microG actually resolves.
            val renamed = target.removeSuffix(".android.gms") + name.removePrefix("com.google")
            for (action in listOf(name, renamed).distinct()) {
                if (pm.resolveService(Intent(intent).setAction(action).setPackage(target), 0) == null) continue
                intent.action = action
                intent.setPackage(target)
                logOnce("microG: $name -> ${if (action == name) "" else "$action @ "}$target")
                return true
            }
        }
        logOnce("microG: refused $name (microG has no equivalent)")
        return false
    }

    // Clients that look their service up dynamically (spa, ServiceBindIntentUtils) get Play Services' chimera proxy
    // service back with the real action in the data, chimera-action:<action>, so the class name doesn't say which API
    // it is. Any client whose minimum Play Services version is 211700000 or newer binds this way.
    private fun chimeraAction(intent: Intent): String? =
        intent.data?.takeIf { it.scheme == CHIMERA_SCHEME }?.schemeSpecificPart

    // Phenotype and friends rebind many times per session; one line per distinct event keeps the log readable
    private val logged = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    private fun logOnce(msg: String) {
        // Count every use, not just the first one the log keeps for readability
        when {
            msg.startsWith("flag:") -> Status.used("flags")
            msg.startsWith("microG:") -> Status.used("microG")
            msg.startsWith("telemetry:") -> Status.used("telemetry binds")
            msg.startsWith("phone screen:") -> Status.used("phone screen")
        }
        if (logged.add(msg)) log(msg)
    }

    // The telemetry flags quiet Android Auto's loggers, but it still hands logs to Play Services' Clearcut, usage
    // reporting and client telemetry services. A refused bind reads as "service not found" and the client libraries
    // drop the logs. Hooked before the microG switch, so these never get redirected.
    private fun hookTelemetryBinds() {
        val block = object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val intent = param.args.firstOrNull { it is Intent } as? Intent ?: return
                val name = listOfNotNull(chimeraAction(intent), intent.component?.className, intent.action)
                    .firstOrNull { n -> TELEMETRY_SERVICES.any { n.endsWith(it) } } ?: return
                param.result = if (param.method.name == "bindService") false else null
                logOnce("telemetry: blocked $name")
            }
        }
        for (klass in listOf("android.content.ContextWrapper", "android.app.ContextImpl")) {
            val c = XposedHelpers.findClass(klass, cl)
            XposedBridge.hookAllMethods(c, "bindService", block)
            XposedBridge.hookAllMethods(c, "startService", block)
            XposedBridge.hookAllMethods(c, "startForegroundService", block)
        }
    }

    @Volatile private var microGChecked = false
    private var microG: String? = null

    // The installed microG app, found once per process by a class every microG fork keeps (GetToken), since its package
    // name is up to whoever builds it. Takes the hooked call's context because some calls come before Android Auto's
    // Application exists.
    private fun microGPackage(context: Context): String? {
        if (microGChecked) return microG
        synchronized(this) {
            if (!microGChecked) {
                microG = try {
                    @Suppress("DEPRECATION")
                    context.packageManager.getInstalledPackages(PackageManager.GET_SERVICES)
                        .firstOrNull { it.packageName != GMS_PACKAGE && it.services?.any { s -> s.name == GMS_GET_TOKEN } == true }
                        ?.packageName
                } catch (t: Throwable) {
                    log("microG: detection failed: $t")
                    null
                }
                microGChecked = true
                log(
                    when {
                        microG != null -> "microG: Android Auto uses $microG instead of Play Services"
                        isMicroG(context, GMS_PACKAGE) -> "microG: microG is installed as Play Services itself, nothing to route"
                        else -> "microG: no microG app installed, nothing changed"
                    }
                )
            }
        }
        return microG
    }

    private fun isMicroG(context: Context, pkg: String) = try {
        context.packageManager.getPackageInfo(pkg, PackageManager.GET_SERVICES).services?.any { it.name.startsWith("org.microg.") } == true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    // ofa and oex implement the startup layout's app and map regions: ofa.c answers for the app region (empty
    // stock intent) and oex.c for the map and map-compat regions (oey/oez) with the default navigation app.
    // 18.3 allows only one region in a group to name a component on its initial intent, so the map providers
    // must answer with an empty intent while the app region names the launcher. Point the app region at the
    // launcher instead, and disable autoplay: neb.get builds and caches an ndy decision (a is the ndx verdict,
    // b the nav component), so force the cached decision to ndx.e, "no autoplay: user opted out". (18.2:
    // nta/ntd and msf/msb.)
    private fun hookStartOnLauncher() {
        // The map region provider is shared by both map providers. Install it first so a failure here
        // leaves the app region's stock empty intent alone instead of giving the group two initial
        // intents with components.
        val mapRegion = mapRegionClass()
        val mapIntent = methodBySig(mapRegion, "c", Intent::class.java)
            ?: error("no map region intent method on ${mapRegion.name}")
        XposedBridge.hookMethod(mapIntent, object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam) = Intent()
        })
        val appRegion = appRegionClass()
        val appIntent = methodBySig(appRegion, "c", Intent::class.java)
            ?: error("no app region intent method on ${appRegion.name}")
        XposedBridge.hookMethod(appIntent, object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam) =
                Intent().setComponent(ComponentName(GEARHEAD, APP_LAUNCHER))
        })
        // Autoplay computes its decision from the autoplay_on_start preference and caches it; the
        // verdict enum's last constant is "user opted out".
        val autoplay = autoplayClass()
        val verdict = autoplayVerdictClass()
        val optedOut = enumConstant(verdict, "e", (verdict.enumConstants?.size ?: 5) - 1)
        val get = methodBySig(autoplay, "get", Any::class.java)
            ?: error("no autoplay decision method on ${autoplay.name}")
        XposedBridge.hookMethod(get, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                // The decision's verdict field is final: mutate the cached decision rather than
                // replace the result, which the autoplay holder caches
                val decision = param.result ?: return
                setFieldValue(decision, "a", verdict, optedOut)
            }
        })
        log("start on launcher: app region opens the launcher, autoplay off")
    }

    // Android Auto closes the current car connection when a USB accessory detaches, even for a charger: one
    // receiver is registered once and for all (18.3: kag, registered by jrl), and other receivers are per-connection
    // (18.3: sfe and tto) and only registered for USB connections. The developer server's connections (the phone
    // screen's) aren't USB, and there's one car connection at a time, so all of these are left alone while that's the
    // latest one.
    //
    // Two renames can't break this. The connection type is the second int of the method every car connection is
    // registered through, which also takes a kept GMS CarInfoInternal, so its descriptor survives. And the receivers
    // all extend one abstract base that turns onReceive into a(Intent) (18.3: suu and xrv), so hooking its onReceive,
    // a framework method name, silences the broadcast for every one of them at once.
    private fun keepPhoneScreenOnUsbChanges() {
        val connection = dex.method(
            "usb.connection", "jju", "ar",
            Long::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            "com.google.android.gms.carsetup.CarInfoInternal", "kab", Boolean::class.javaPrimitiveType,
        ) {
            paramTypes("long", "int", "com.google.android.gms.carsetup.CarInfoInternal", null, "boolean")
            returnType("void")
        } ?: error("no car connection method")
        XposedBridge.hookMethod(connection, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                connectionType = param.args[1] as Int
            }
        })
        val base = usbReceiverBase() ?: error("no USB detach receiver base")
        val ignoreUsbDetach = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val intent = param.args[1] as? Intent ?: return
                if (connectionType == DEVELOPER_SERVER_CONNECTION && intent.action == USB_ACCESSORY_DETACHED) param.result = null
            }
        }
        for (method in base) XposedBridge.hookMethod(method, ignoreUsbDetach)
        log("USB detach ignored by ${base.joinToString { it.declaringClass.name }}")
    }

    // The receivers for USB detach are the classes that handle its action; they all share one base,
    // which is the class that declares onReceive (sku in 18.2, tried first). A class that only mentions
    // the action (xjg in 18.2.664604, a generic receiver base) is not a receiver itself, so the search
    // starts above every match
    private fun usbReceiverBase(): List<Method>? {
        val named = XposedHelpers.findClassIfExists("sku", cl)?.takeIf { isUsbReceiverBase(it) }
        if (named != null) return listOf(named.getDeclaredMethod("onReceive", Context::class.java, Intent::class.java))
        val receivers = dex.classes("usb.receivers") { usingEqStrings(USB_ACCESSORY_DETACHED) }
        val bases = receivers.mapNotNull { receiver ->
            var at: Class<*>? = receiver.superclass
            while (at != null && !isUsbReceiverBase(at)) at = at.superclass
            at
        }.distinct()
        if (bases.isEmpty()) log("USB detach receivers have no shared base: $receivers")
        // Without a base, the receivers that handle the broadcast themselves are still hookable
        val targets = bases.ifEmpty { receivers.filter { c -> c.declaredMethods.any { it.name == "onReceive" } } }
        if (targets.size > 1) log("USB detach receivers share ${targets.size} bases: $targets")
        return targets.takeIf { it.isNotEmpty() }
            ?.mapNotNull { runCatching { it.getDeclaredMethod("onReceive", Context::class.java, Intent::class.java) }.getOrNull() }
    }

    private fun isUsbReceiverBase(c: Class<*>): Boolean =
        Modifier.isAbstract(c.modifiers) && c.superclass?.name == "android.content.BroadcastReceiver" &&
            c.declaredMethods.any { it.name == "onReceive" } &&
            c.declaredMethods.any { Modifier.isAbstract(it.modifiers) && it.parameterTypes.contentEquals(arrayOf(Intent::class.java)) }

    @Volatile private var connectionType = 0

    // The phone screen's side inside Android Auto: link it to the head unit server (linkPhoneScreen), keep that server
    // (it listens on port 5277 of every network) on the phone itself, and accept exactly AA Next's certificate besides
    // the ones chaining to Google's Automotive Link root (the trust manager next to syi in its car SSLContext).
    private fun hookPhoneScreen() {
        XposedHelpers.findAndHookMethod(PHONE_SCREEN_SERVER, cl, "onStartCommand", Intent::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if ((param.args[0] as? Intent)?.getBooleanExtra(PhoneScreen.EXTRA_LINK, false) != true) return
                val service = param.thisObject as Context
                Thread({ linkPhoneScreen(service) }, "AA Next phone screen link").start()
            }
        })
        XposedHelpers.findAndHookMethod(ServerSocket::class.java, "bind", SocketAddress::class.java, Int::class.javaPrimitiveType, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if ((param.args[0] as? InetSocketAddress)?.port == PhoneScreen.PORT) {
                    param.args[0] = InetSocketAddress(InetAddress.getByName(PhoneScreen.HOST), PhoneScreen.PORT)
                }
            }
        })
        XposedHelpers.findAndHookMethod(SSLContext::class.java, "init", Array<KeyManager>::class.java, Array<TrustManager>::class.java, SecureRandom::class.java, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!isCarKeyManager((param.args[0] as? Array<*>)?.firstOrNull())) return
                val google = (param.args[1] as? Array<*>)?.firstOrNull() as? X509TrustManager ?: return
                val context = (AndroidAppHelper.currentApplication() ?: bridgeContext()) ?: return
                val certificate = moduleContext(context).assets.open("headunit/cert.pem").use {
                    CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
                }
                param.args[1] = arrayOf<TrustManager>(PhoneScreenTrust(google, certificate))
                logOnce("phone screen: accepting AA Next's certificate next to Google's")
            }
        })
    }

    // The key manager Android Auto builds for a car connection (syi in 18.2, szl in 664604): it presents the
    // head unit's client certificate and holds the trust manager that verifies the car's. Its name changes
    // with every build, so it is recognised by its shape: an X509KeyManager with exactly one X509TrustManager.
    private fun isCarKeyManager(manager: Any?): Boolean {
        val cls = manager?.javaClass ?: return false
        if (!X509KeyManager::class.java.isAssignableFrom(cls)) return false
        return cls.declaredFields.count { it.type == X509TrustManager::class.java } == 1
    }

    // Every frame rate the managers pick (kju per mode, kjv static) is applied through jkv.B, which configures the
    // encoder (jtj.w, the codec's frame rate) and every rendered surface with it. Capping it there caps them all:
    // every frame is drawn, H.264-encoded and encrypted on the phone, so 30 halves that work (and the bitrate) on
    // 60 fps cars. (17.6: ivf.a with xqe.)
    //
    // The applied rate also reaches the encoder's MediaFormat, whose setInteger is a framework method, so that is
    // capped as well: if jkv.B is renamed the encoder still never sees more than 30, and the log shows whether the
    // named entry point was found.
    private fun hookFrameRate() {
        XposedHelpers.findAndHookMethod(MediaFormat::class.java, "setInteger", String::class.java, Int::class.javaPrimitiveType, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args[0] == "frame-rate" && (param.args[1] as Int) > FRAME_RATE_CAP) param.args[1] = FRAME_RATE_CAP
            }
        })
        // jkv logs setFrameRateRestriction(%s), and B is its only (int) method: the class's name can change, that
        // log line and the method's shape can't
        val apply = dex.method("frame.rate", "jkv", "B", Int::class.javaPrimitiveType) {
            declaredClass { usingEqStrings(FRAME_RATE_LOG) }
            paramTypes("int")
            returnType("void")
        }
        if (apply == null) {
            log("frame rate: MediaFormat capped at $FRAME_RATE_CAP, no setFrameRateRestriction hook")
            Status.installed("frame rate", "MediaFormat only")
            return
        }
        XposedBridge.hookMethod(apply, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args[0] as Int > FRAME_RATE_CAP) param.args[0] = FRAME_RATE_CAP
            }
        })
        log("frame rate: MediaFormat and setFrameRateRestriction capped at $FRAME_RATE_CAP")
        Status.installed("frame rate", "MediaFormat and setFrameRateRestriction")
    }

    // Android Auto's own developer setting "Video resolution" (car_video_resolution in its carservice prefs) limits
    // which of the car's video sizes it accepts. Reading the preference through the framework's
    // SharedPreferencesImpl.getString answers it with the user's choice, which is what changing the setting in
    // Android Auto's own developer screen does; Android Auto still checks the car offers that size before using it
    // (jto.D, whose i holds the car's yqf configs with the size code in c). RESOLUTION_SIZES holds the car's
    // protocol codes, which yqe.b maps to sizes (1 = 480p, 2 = 720p landscape, 6 = portrait). (17.6: ivn.B with xqd.)
    private fun hookResolution(resolution: String) {
        if (resolution !in RESOLUTION_SIZES) {
            log("resolution: $resolution is not a size Android Auto knows")
            Status.failed("resolution", IllegalArgumentException("$resolution is not a size Android Auto knows"))
            return
        }
        XposedHelpers.findAndHookMethod("android.app.SharedPreferencesImpl", cl, "getString", String::class.java, String::class.java, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args[0] == "car_video_resolution") param.result = resolution
            }
        })
        log("resolution: answering $resolution")
        Status.installed("resolution", resolution)
    }

    // Start on launcher alone shows only the apps the user opened. Recents must not turn this on: the canonical
    // layout it needs replaces the rail's 9-dot app drawer button with the dashboard icon, while the recents button
    // is meant to sit beside that 9-dot button, not take its place
    private fun onlyOpenApps() = Prefs.on(prefs, Prefs.START_ON_LAUNCHER)

    // The navigation app on the car screen, the music app the user opened, and every app opened this drive with its
    // category, newest last. An app stays open after you switch away (music keeps playing) until it's closed. All of
    // this lives in :projection, where the dashboard and the recents screen run.
    @Volatile private var openNav: ComponentName? = null
    @Volatile private var navRegion: Any? = null
    @Volatile private var openMedia: ComponentName? = null
    private val openApps = java.util.Collections.synchronizedMap(LinkedHashMap<ComponentName, String>())

    // oeg.k(region, app, time) records the app now showing in a region, or null when it went away; off.a() is the
    // app's component and off.b its category (ofc: NAVIGATION, MEDIA, ...). ofr.c is what a launcher item runs, and
    // Android Auto doesn't put those through oeg.k, so record the tap as well. (18.2: nsj.k with nti, ntv.c.)
    private fun trackOpenApps() {
        val tracker = activityTrackerClass()
        val region = XposedHelpers.findClass(CAR_REGION_ID, cl)
        val track = methodBySig(
            tracker, "k", Void.TYPE, region, appEntryClass(), Long::class.javaPrimitiveType!!,
        ) ?: error("no region app tracking method on ${tracker.name}")
        XposedBridge.hookMethod(track, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val regionArg = param.args[0]
                val app = param.args[1]
                val component = app?.let { invokeBySig(it, "a", ComponentName::class.java) as? ComponentName }
                val category = app?.let { appCategory(it) ?: "APP" }
                if (component != null && category != null && component.className !in NOT_APPS) {
                    recordOpenApp(component, category)
                }
                when (category) {
                    "NAVIGATION" -> {
                        openNav = component
                        navRegion = regionArg
                    }
                    "MEDIA" -> openMedia = component
                    else -> if (regionArg == navRegion) {
                        openNav = null
                        navRegion = null
                    }
                }
            }
        })
        // A launcher item's click records the tap Android Auto does not put through the tracker; the
        // entry it carries is the item base's app-entry field.
        val item = appLauncherItemClass()
        val tap = methodBySig(item, "c", Void.TYPE) ?: error("no launcher item click method on ${item.name}")
        XposedBridge.hookMethod(tap, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val app = fieldValue(param.thisObject, null, appEntryClass()) ?: return
                val component = invokeBySig(app, "a", ComponentName::class.java) as? ComponentName ?: return
                recordOpenApp(component, appCategory(app) ?: "APP")
            }
        })
        log("open apps: ${tracker.name}.${track.name} and launcher taps record each app")
    }

    private fun recordOpenApp(component: ComponentName, category: String) {
        if (component.className in NOT_APPS) return
        openApps.remove(component)
        openApps[component] = category
        reconnectMusicApp(component.packageName)
        scheduleRailRecents()
    }

    // The category is an enum whose constants are renamed with the build, but its public int field h is the id that
    // Android Auto compares against: 1 navigation, 3 media (ntf.h in 664604, nsf.h in 18.2). Every other app is a
    // plain app, which recents shows the same way; it is not a category Android Auto treats specially.
    private fun appCategory(app: Any): String? = try {
        val category = fieldValue(app, null, categoryClass()) ?: return null
        when (intFieldValue(category, "h")) {
            1 -> "NAVIGATION"
            3 -> "MEDIA"
            else -> "APP"
        }
    } catch (_: Throwable) {
        null
    }

    // okm is the dashboard facade (ofm/ofx behind it) and p(boolean, animation) is the one entry point that shows
    // the dashboard (map and cards); it first starts the default navigation app if none runs. Show it only when
    // navigation and music are both open; otherwise the rail button switches between the launcher and the one open
    // app. oeg.f() is the app now showing. (18.2: nxu/nxk.p.)
    private fun dashboardShowsOnlyOpenApps() {
        val dashboard = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val nav = openNav
                val media = openMedia
                if (nav != null && media != null) return
                param.result = null
                val launcher = ComponentName(GEARHEAD, APP_LAUNCHER)
                val showing = showingApp()
                // Starting the open app again is what its launcher icon does: it comes to the front on its own
                startCarApp(if (showing == launcher) nav ?: media ?: launcher else launcher)
            }
        }
        val show = methodBySig(
            dashboardClass(), "q", Void.TYPE,
            Boolean::class.javaPrimitiveType!!, XposedHelpers.findClass(ANIMATION_PARAMS, cl),
        ) ?: error("no dashboard show method")
        XposedBridge.hookMethod(show, dashboard)
        log("open apps: dashboard shows only open apps")
    }

    // Android Auto's own way to start an app on the car screen: the projection context singleton's
    // i(Intent), which wraps k(Intent, options) with the default car activity options.
    private fun startCarApp(component: ComponentName, intent: Intent = Intent()) {
        val contextClass = projectionContextClass()
        val starter = invokeStaticBySig(contextClass, "a", contextClass) ?: return
        invokeBySig(starter, "i", Void.TYPE, listOf(Intent::class.java), intent.setComponent(component))
    }

    // The app now showing on the car display (the tracker's current entry for the main region, whose
    // component method answers), read before the recents screen opens so a second tap on the recents
    // button can put that screen back
    private fun showingApp(): ComponentName? = runCatching {
        val tracker = activityTrackerClass()
        val shown = invokeStaticBySig(tracker, "b", tracker) ?: return@runCatching null
        val app = invokeBySig(shown, "f", appEntryClass()) ?: return@runCatching null
        invokeBySig(app, "a", ComponentName::class.java) as? ComponentName
    }.getOrNull()

    private fun hookRecents() {
        recentsButton()
        recentsScreen()
        closeReceiver()
        keepClosedMusicAppsClosed()
        log("recents: button, screen and close receiver hooked")
    }

    // The recents screen while it is resumed on the car display, and the screen it covered when it opened, so a
    // second tap on the recents button puts that screen back instead of opening the same screen again
    @Volatile private var shownRecents: Any? = null
    @Volatile private var screenBeforeRecents: ComponentName? = null

    // Tapping the recents button opens the recents screen; tapping it again closes that screen and returns to what
    // was showing before, instead of bringing the same screen forward again
    private fun recentsTap() {
        val screen = shownRecents
        if (screen != null) {
            log("recents: tapped, closing the recents screen")
            shownRecents = null
            val back = screenBeforeRecents ?: ComponentName(GEARHEAD, APP_LAUNCHER)
            screenBeforeRecents = null
            safely("recents") { leaveRecents(screen, back) }
            return
        }
        log("recents: tapped, opening the recents screen")
        screenBeforeRecents = showingApp() ?: ComponentName(GEARHEAD, APP_LAUNCHER)
        try {
            startCarApp(ComponentName(GEARHEAD, RECENTS_HOST), Intent().putExtra(EXTRA_RECENTS, true))
        } catch (t: Throwable) {
            log("recents: starting the recents screen failed: $t\n${Log.getStackTraceString(t)}")
        }
    }

    // The rail fragment (pba, 18.2 onn) keeps the apps button (launcher_and_dashboard_icon), or next to phone apps the
    // exit button (native_app_exit_icon), alone in a FocusInterceptor at the rail's end with the mic stacked on it.
    // The recents button goes beside that interceptor, not inside it: the interceptor draws the button's focus ring,
    // requires its button as its only child, and throws on any other shape. A plain row takes over the interceptor's
    // slot and, for the apps button, its id, so the mic is still constrained to the pair and moves along with it.
    private fun recentsButton() {
        val created = methodBySig(railFragmentClass(), "onViewCreated", Void.TYPE, View::class.java, Bundle::class.java)
            ?: error("no rail fragment onViewCreated")
        XposedBridge.hookMethod(created, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val root = param.args[0] as View
                logOnce("recents: rail view created (${root.javaClass.simpleName})")
                fun id(name: String) = root.resources.getIdentifier(name, "id", GEARHEAD)
                fun find(name: String): View? = root.findViewById<View>(id(name)) ?: findByIdName(root, id(name))
                val buttons = listOf("launcher_and_dashboard_icon", "native_app_exit_icon").mapNotNull { name ->
                    val view = find(name)
                    logOnce("recents: $name id=${id(name)} -> ${view?.javaClass?.simpleName ?: "not found"}")
                    view
                }
                if (buttons.isEmpty()) {
                    logOnce("recents: no rail buttons in the facet bar")
                    return
                }
                if (root.findViewWithTag<View>(RECENTS_TAG) != null) return
                val rows = buttons.mapNotNull { button ->
                    val row = try {
                        addRecentsBeside(button)
                    } catch (t: Throwable) {
                        log("recents: adding beside ${button.javaClass.simpleName} failed: $t")
                        null
                    }
                    row?.recents?.tag = RECENTS_TAG
                    row
                }
                if (rows.isEmpty()) {
                    logOnce("recents: no recents row could be added")
                    return
                }
                logOnce("recents: button added (${rows.size})")
                // Arranged after the layout pass that reveals the rail's shape, never inside it
                root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    root.post {
                        val vertical = root.height > root.width
                        rows.forEach { it.arrange(vertical, root.width) }
                        if (vertical) fitShortcuts(root, ::id)
                    }
                }
            }
        })

        // 18.3's Cielo UI paints the facet bar with a Compose view (mfb creates mez) instead of the view rail
        // above, so phm never runs. There is no view tree with rail buttons to sit beside, but the fragment root
        // can give recents the bar's first slot and keep the composable rail in the rest: the slot is as thick as
        // the bar, so it matches the rail's touch target and leaves every composable button its own space.
        val composeRail = runCatching { composeRailClass() }.getOrNull()
        if (composeRail != null) {
            safely("recents compose") {
                val create = methodBySigIn(
                    composeRail, "onCreateView", View::class.java,
                    LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
                ) ?: error("no compose rail onCreateView")
                XposedBridge.hookMethod(create, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!composeRail.isInstance(param.thisObject)) return
                        val compose = param.result as? View ?: return
                        if (compose.parent != null) return
                        param.result = RecentsRailLayout(compose.context, compose)
                        logOnce("recents: compose rail slot created (${param.thisObject.javaClass.simpleName})")
                    }
                })
            }
        }
    }

    // Resource ids resolve by name in Android Auto's own package; when a build puts the button in a
    // view from another package, match the id number's entry name while walking the tree instead.
    private fun findByIdName(root: View, id: Int): View? {
        if (id == 0) return null
        fun walk(view: View): View? {
            if (view.id == id) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        return walk(root)
    }

    // The taskbar's shortcuts are Android Auto's navigation, media and phone defaults plus its recent apps, so a
    // phone app starts showing there once it is one of those recents. pba is the rail fragment and pba.c the model
    // (paq); its lazy u creates the recents model (paf), whose p(List) publishes the list and writes the first three
    // to RailHotseat_Recent_Apps_Key. Put the open phone apps there, newest first, and keep the recents Android Auto
    // put there itself. (18.2: onn/ona/omz with the omt item builder.)
    @Volatile private var rail: Any? = null
    private val railRecents = java.util.Collections.synchronizedSet(LinkedHashSet<ComponentName>())
    // Created on first use: the class is constructed in zygote, before this process has a main looper to attach to
    private val railHandler by lazy { Handler(Looper.getMainLooper()) }

    private fun railShowsPhoneApps() {
        val created = methodBySig(railFragmentClass(), "onViewCreated", Void.TYPE, View::class.java, Bundle::class.java)
            ?: error("no rail fragment onViewCreated")
        XposedBridge.hookMethod(created, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                rail = param.thisObject
                // Apps opened before the rail's view (a notification, a phone app started on connect) are merged too
                scheduleRailRecents()
            }
        })
        log("taskbar: opened phone apps join the rail's recent apps")
    }

    // Runs on the main thread because updating the rail's state holders there is what Android Auto does itself
    private fun scheduleRailRecents() {
        if (rail == null) return
        railHandler.post { safely("rail recents") { syncRailRecents() } }
    }

    // Open phone apps, newest first, then the rail's own recents, capped at the three slots Android Auto keeps. Apps
    // added here before but closed since are removed; the recents Android Auto put there itself are kept. pao.b is
    // used rather than pao.u because u filters the taskbar's own defaults and denied apps, which would drop ours.
    private fun syncRailRecents() {
        val fragment = rail ?: return
        val modelClass = railModelClass()
        val model = fieldValue(fragment, "c", modelClass) ?: return
        // The recents holder is the model's only non-final Lazy-shaped field (its other holders are
        // final): the field the model's create method fills in when it is still null.
        fun lazyField(): Field? = fieldByHint(modelClass, "u", null) { f ->
            !Modifier.isFinal(f.modifiers) && f.type.isInterface &&
                f.type.declaredMethods.any { it.parameterCount == 0 && it.returnType == Any::class.java }
        }
        var lazy = lazyField()?.get(model)
        if (lazy == null) {
            // The model's create method builds the lazy; it is normally built when the rail starts, but
            // recents can record an app first
            invokeBySig(model, "y", Void.TYPE)
            lazy = lazyField()?.get(model) ?: return
        }
        val recents = invokeBySig(lazy, "a", Any::class.java) ?: return
        val ours = synchronized(openApps) { openApps.entries.filter { it.value == "APP" }.map { it.key }.asReversed() }
        val current = (invokeBySig(recents, "e", List::class.java) as? List<*>)?.filterIsInstance<ComponentName>().orEmpty()
        synchronized(railRecents) {
            val merged = (ours + current.filter { it !in railRecents && it !in ours }).take(3)
            railRecents.clear()
            railRecents.addAll(ours)
            invokeBySig(recents, "b", Void.TYPE, listOf(List::class.java), merged)
        }
    }

    // The recents button and the button it sits next to: recents first reads top to bottom on a vertical rail. On a
    // horizontal one the button keeps the rail's end and recents goes on its far side: after it when the button is on
    // the left, before it on right-hand drive rails. Called outside layout passes, so moving the views is safe.
    private class RecentsRow(val row: LinearLayout, val recents: View, val native: View) {
        fun arrange(vertical: Boolean, railWidth: Int) {
            val nativeOnLeft = IntArray(2).also { native.getLocationInWindow(it) }[0] < railWidth / 2
            val recentsFirst = vertical || !nativeOnLeft
            val orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (row.orientation == orientation && (row.getChildAt(0) === recents) == recentsFirst) return
            row.orientation = orientation
            row.removeView(recents)
            row.addView(recents, if (recentsFirst) 0 else 1)
        }
    }

    // The shortcut column (dock_container) is centred on the whole rail, so the recents button's taller stack would
    // push shortcuts into the mic. Fit them between the status bar and the mic, scaled down as needed but not below a
    // rail button's icon size; any that still don't fit are collapsed.
    private val shortcutSizes = java.util.WeakHashMap<View, Int>()

    private fun fitShortcuts(root: View, id: (String) -> Int) {
        val dock = root.findViewById<View>(id("dock_container")) ?: return
        val column = root.findViewById<ViewGroup>(id("rail_hotseat_container")) ?: return
        fun top(view: View) = IntArray(2).also { view.getLocationInWindow(it) }[1]
        fun shown(name: String) = root.findViewById<View>(id(name))?.takeIf { it.visibility == View.VISIBLE && it.height > 0 }
        val above = listOfNotNull(shown("status_bar"), shown("etc_icon")).maxOfOrNull { top(it) + it.height } ?: 0
        val below = listOfNotNull(shown("ongoing_widget_container"), shown("assistant_icon_container")).minOfOrNull { top(it) } ?: return
        val shortcuts = (0 until column.childCount).map { column.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        if (shortcuts.isEmpty()) return
        val full = shortcuts.maxOf { shortcutSizes.getOrPut(it) { it.layoutParams.height } }
        val smallest = root.resources.getDimensionPixelSize(root.resources.getIdentifier("coolwalk_rail_button_icon_size", "dimen", GEARHEAD))
        val space = below - above
        val size = (space / shortcuts.size).coerceIn(minOf(smallest, full), full)
        shortcuts.forEachIndexed { i, shortcut ->
            val height = if (i < space / size) size else 0
            if (shortcut.layoutParams.height != height) shortcut.layoutParams = shortcut.layoutParams.apply { this.height = height }
            shortcut.scaleX = size.toFloat() / full
            shortcut.scaleY = size.toFloat() / full
        }
        val centre = top(dock) - dock.translationY + dock.height / 2f
        val shift = (above + below) / 2f - centre
        if (Math.abs(dock.translationY - shift) > 1) dock.translationY = shift
    }

    // The button stays in the FocusInterceptor it came in: that view holds its focus ring, needs the button as its
    // only child, and is what the rail's focus navigation lands on. The recents button goes beside the interceptor in
    // a plain row taking over its slot and id, so the apps button keeps working and the mic keeps its constraint.
    private fun recentsIcon(context: Context): ImageView = ImageView(context).apply {
        val module = moduleContext(context)
        setImageDrawable(module.getDrawable(R.drawable.ic_recents)?.mutate()?.apply { setTint(RAIL_ICON) })
        val ripple = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)) {
            setBackgroundResource(ripple.resourceId)
        }
        contentDescription = module.getString(R.string.recents_title)
        setOnClickListener { recentsTap() }
        isFocusable = true
    }

    private fun recentsButtonView(context: Context, size: Int, height: Int): ImageView = recentsIcon(context).apply {
        val padding = size * 11 / 40
        setPadding(padding, padding, padding, padding)
        layoutParams = LinearLayout.LayoutParams(size, height)
    }

    // The Cielo rail is a Compose view (mez), so there is no rail button view to put recents beside. Give the
    // fragment root two slots instead: recents takes a strip as thick as the rail and the compose view keeps the
    // rest. A horizontal rail gets recents at its leading end, a vertical one at the bottom (where a vertical
    // rail's apps button is), and the rail content shifts along instead of being covered.
    private inner class RecentsRailLayout(context: Context, private val compose: View) : ViewGroup(context) {
        private val button = recentsIcon(context)
        private val maxThickness = (240 * resources.displayMetrics.density).toInt()
        private var thickness = 0
        private var loggedThickness = -1

        init {
            // The facet bar window paints its background through the Compose rail; give the strip taken from it the
            // same dark car surface so the recents button does not sit in a transparent notch.
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(compose, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(button, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = View.MeasureSpec.getSize(widthMeasureSpec)
            val height = View.MeasureSpec.getSize(heightMeasureSpec)
            val vertical = height > width
            val slot = if (vertical) width else height
            // A facet bar window is one button thick; anything much larger is not the rail (some builds host it in a
            // full-screen window), so keep that view whole instead of carving a giant strip out of it.
            if (slot <= 0 || slot > maxThickness) {
                compose.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                button.visibility = View.GONE
                setMeasuredDimension(width, height)
                return
            }
            button.visibility = View.VISIBLE
            val composeWidth = if (vertical) width else (width - slot).coerceAtLeast(1)
            val composeHeight = if (vertical) (height - slot).coerceAtLeast(1) else height
            compose.measure(
                View.MeasureSpec.makeMeasureSpec(composeWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(composeHeight, View.MeasureSpec.EXACTLY),
            )
            if (slot != thickness) {
                thickness = slot
                val padding = slot * 11 / 40
                button.setPadding(padding, padding, padding, padding)
            }
            button.measure(
                View.MeasureSpec.makeMeasureSpec(slot, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(slot, View.MeasureSpec.EXACTLY),
            )
            setMeasuredDimension(width, height)
            if (slot != loggedThickness) {
                loggedThickness = slot
                log("recents: compose rail ${width}x$height, button ${slot}px")
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val width = r - l
            val height = b - t
            if (button.visibility != View.VISIBLE || thickness <= 0) {
                compose.layout(0, 0, width, height)
                button.layout(0, 0, 0, 0)
            } else if (height > width) {
                val composeHeight = (height - thickness).coerceAtLeast(0)
                compose.layout(0, 0, width, composeHeight)
                button.layout(0, composeHeight, width, height)
            } else {
                compose.layout(thickness, 0, width, height)
                button.layout(0, 0, thickness, height)
            }
        }
    }

    private fun addRecentsBeside(next: View): RecentsRow? {
        val interceptor = next.parent as? ViewGroup ?: return addRecentsBesideFallback(next)
        if (interceptor.childCount != 1) return addRecentsBesideFallback(next)
        val host = interceptor.parent as? ViewGroup ?: return addRecentsBesideFallback(next)
        val context = next.context
        val size = next.layoutParams.width
        val height = next.layoutParams.height
        val button = recentsButtonView(context, size, height)
        val index = host.indexOfChild(interceptor)
        if (index < 0) return addRecentsBesideFallback(next)
        val params = interceptor.layoutParams
        val container = interceptor.id
        host.removeView(interceptor)
        interceptor.id = View.NO_ID
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            id = container
            addView(button, LinearLayout.LayoutParams(size, height))
            addView(interceptor, LinearLayout.LayoutParams(size, height))
        }
        host.addView(row, index, params)
        logOnce("recents: button added beside ${next.javaClass.simpleName} in ${host.javaClass.simpleName}")
        return RecentsRow(row, button, next)
    }

    // Fallback for builds where the rail button is not alone in its FocusInterceptor: wrap the
    // button itself in the same plain row, in its parent's slot and with its id.
    private fun addRecentsBesideFallback(next: View): RecentsRow? {
        val host = next.parent as? ViewGroup ?: return null
        val index = host.indexOfChild(next)
        if (index < 0) return null
        val context = next.context
        val size = next.layoutParams.width
        val height = next.layoutParams.height
        val button = recentsButtonView(context, size, height)
        val params = next.layoutParams
        val container = next.id
        host.removeView(next)
        next.id = View.NO_ID
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            id = container
            addView(button, LinearLayout.LayoutParams(size, height))
            addView(next, LinearLayout.LayoutParams(size, height))
        }
        host.addView(row, index, params)
        log("recents: button added beside apps button (fallback layout)")
        return RecentsRow(row, button, next)
    }

    // The recents screen borrows the climate control screen (mun, the HVac car activity, 18.2's miu, which only cars
    // with climate controls use). shq.s reads a car activity's start intent (what the host launched it with), shq.P is
    // its onNewIntent, and shq.di finishes it (18.2: rua.s, rvk.e, rua.di). The view is set with qmg.x, the View
    // overload; qmg.w takes a layout resource instead.
    private fun recentsScreen() {
        val hvac = recentsHostClass()
        val host = carHostClass()
        val setup = methodBySig(hvac, "a", Void.TYPE, Bundle::class.java)
            ?: error("no recents host setup on ${hvac.name}")
        XposedBridge.hookMethod(setup, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val screen = param.thisObject
                if ((invokeBySig(screen, "s", Intent::class.java) as? Intent)?.getBooleanExtra(EXTRA_RECENTS, false) == true) {
                    logOnce("recents: host started with the recents extra")
                    showRecents(screen)
                }
            }
        })
        val newIntent = methodBySig(host, "P", Void.TYPE, Intent::class.java)
            ?: error("no car host intent method on ${host.name}")
        XposedBridge.hookMethod(newIntent, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!hvac.isInstance(param.thisObject)) return
                if ((param.args[0] as Intent).getBooleanExtra(EXTRA_RECENTS, false)) {
                    logOnce("recents: host received the recents extra again")
                    showRecents(param.thisObject)
                }
            }
        })
        // The recents screen is over once it pauses, is destroyed or finishes (an app opened from it, the back
        // gesture, or a second tap), so the next tap on the recents button opens it fresh. mun inherits J and K from
        // sjd/siz/shq, which override them without calling shq's empty versions, so hook every declaration in its
        // chain rather than only the base class.
        val over = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.thisObject === shownRecents) {
                    shownRecents = null
                    screenBeforeRecents = null
                }
            }
        }
        val lifecycle = mutableSetOf<Method>()
        var at: Class<*>? = hvac
        while (at != null && at != Any::class.java) {
            for (name in arrayOf("J", "K", "di", "dh")) {
                at.declaredMethods.firstOrNull {
                    it.name == name && it.parameterCount == 0 && it.returnType == Void.TYPE
                }?.let { lifecycle += it }
            }
            at = at.superclass
        }
        for (method in lifecycle) XposedBridge.hookMethod(method, over)
    }

    private fun showRecents(screen: Any) {
        shownRecents = screen
        safely("recents") {
            val context = screen as Context
            val view = RecentsScreen(
                context, moduleContext(context), openApps.keys.toList(),
                onOpen = { leaveRecents(screen, it) },
                onClose = {
                    closeApp(context, it)
                    afterClosing(screen)
                },
                onCloseAll = {
                    openApps.keys.toList().forEach { closeApp(context, it) }
                    afterClosing(screen)
                },
            ).build()
            // A refusal here leaves Android Auto's climate placeholder on screen, so report it instead of only throwing
            log("recents: showing ${openApps.size} open app(s)")
            invokeBySig(screen, "x", Void.TYPE, listOf(View::class.java), view)
        }
    }

    // One app left: it gets the screen to itself. None left: the launcher. Otherwise the updated list.
    private fun afterClosing(screen: Any) {
        val left = openApps.keys.toList()
        when (left.size) {
            0 -> leaveRecents(screen, ComponentName(GEARHEAD, APP_LAUNCHER))
            1 -> leaveRecents(screen, left.first())
            else -> showRecents(screen)
        }
    }

    // Opens the app, then finishes the recents screen (shq.di, 18.2's rua.di) so the next time it opens fresh
    private fun leaveRecents(screen: Any, app: ComponentName) {
        if (screen === shownRecents) {
            shownRecents = null
            screenBeforeRecents = null
        }
        startCarApp(app)
        invokeBySig(screen, "dh", Void.TYPE)
    }

    // Asks :car to stop the app's car screen, then AA Next to stop the app itself (not Android Auto's own apps). Music
    // apps show through Android Auto's media screen and Car App Library apps through its template hosts (navigation
    // apps their own), so those are stopped for them; music is also paused.
    private fun closeApp(context: Context, app: ComponentName) {
        val category = openApps.remove(app)
        // The screen the recents button would go back to is gone, so a second tap falls back to the launcher
        if (app == screenBeforeRecents) screenBeforeRecents = null
        scheduleRailRecents()
        if (app == openNav) {
            openNav = null
            navRegion = null
        }
        val carScreen = when {
            category == "MEDIA" -> {
                if (app == openMedia) openMedia = null
                endMusicConnections(app.packageName)
                val audio = context.getSystemService(AudioManager::class.java)
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
                ComponentName(GEARHEAD, MEDIA_HOST)
            }
            app.packageName == GEARHEAD || isCarAppLibraryApp(context, app) ->
                ComponentName(GEARHEAD, if (category == "NAVIGATION") TEMPLATE_NAV_HOST else TEMPLATE_HOST)
            else -> app
        }
        context.sendBroadcast(Intent(ACTION_CLOSE).setPackage(GEARHEAD).putExtra(EXTRA_COMPONENT, carScreen))
        if (app.packageName != GEARHEAD) Thread {
            safely("stop app", track = false) { context.contentResolver.call(AndroidAutoBridge.URI, AndroidAutoBridge.STOP_APP, app.packageName, null) }
        }.start()
    }

    // Android Auto keeps a media connection (nbe, a LiveData, 18.2's mpl) to the music app it shows and reconnects
    // when it dies (s, up to five attempts, each calling a), which would start a closed app again. A closed app's
    // connections are ended (b), shown disconnected (m with nba.a(ncd.f), what AA shows for a connection it ended
    // itself at the end of a car session) and kept from connecting (a) until it's opened again.
    private val musicConnections = java.util.Collections.synchronizedList(ArrayList<java.lang.ref.WeakReference<Any>>())
    private val closedMusicApps: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun keepClosedMusicAppsClosed() {
        val connection = mediaConnectionClass()
        XposedBridge.hookAllConstructors(connection, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                musicConnections += java.lang.ref.WeakReference(param.thisObject)
            }
        })
        val connect = methodBySig(connection, "a", Void.TYPE)
            ?: error("no music connect method on ${connection.name}")
        XposedBridge.hookMethod(connect, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (musicApp(param.thisObject) in closedMusicApps) param.result = null
            }
        })
        val contextClass = projectionContextClass()
        val options = carOptionsClass()
        val launch = methodBySig(contextClass, "k", Void.TYPE, Intent::class.java, options)
            ?: error("no projection launch method on ${contextClass.name}")
        XposedBridge.hookMethod(launch, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                (param.args[0] as Intent).component?.let { reconnectMusicApp(it.packageName) }
            }
        })
    }

    private fun musicApp(connection: Any) =
        (fieldValue(connection, "k", ComponentName::class.java) as ComponentName).packageName

    private fun musicConnectionsOf(app: String) = synchronized(musicConnections) {
        musicConnections.removeAll { it.get() == null }
        musicConnections.mapNotNull { it.get() }.filter { musicApp(it) == app }
    }

    // The non-connected state builder for a status: the state class' static (status) -> state method
    private fun connectionState(statusField: String, ordinal: Int) = invokeStaticBySig(
        musicStateClass(), "a", musicStateClass(),
        listOf(musicStatusClass()),
        enumConstant(musicStatusClass(), statusField, ordinal),
    )

    // DISCONNECTED_OUT_OF_CONNECTION_LIFECYCLE (f, ordinal 5)
    private fun endMusicConnections(app: String) {
        closedMusicApps += app
        val state = connectionState("f", 5)
        for (connection in musicConnectionsOf(app)) {
            invokeBySig(connection, "b", Void.TYPE)
            invokeBySig(connection, "m", Void.TYPE, listOf(musicStateClass()), state)
        }
    }

    // RECONNECTING (e, ordinal 4): for the connections still watched (n, hasActiveObservers)
    private fun reconnectMusicApp(app: String) {
        if (!closedMusicApps.remove(app)) return
        val connecting = connectionState("e", 4)
        for (connection in musicConnectionsOf(app)) {
            if (invokeBySig(connection, "n", Boolean::class.javaPrimitiveType!!) != true) continue
            invokeBySig(connection, "m", Void.TYPE, listOf(musicStateClass()), connecting)
            invokeBySig(connection, "a", Void.TYPE)
        }
    }

    private fun isCarAppLibraryApp(context: Context, app: ComponentName) = context.packageManager
        .queryIntentServices(Intent("androidx.car.app.CarAppService").setPackage(app.packageName), 0)
        .any { it.serviceInfo.name == app.className }

    @Volatile private var carActivities: Any? = null

    // jwz, the car activity manager of each car connection (18.2 jme, 17.6 ioh), lives in :car. The recents screen
    // asks it to close an app with a broadcast only Android Auto itself can send: a not-exported receiver, or before
    // Android 13 Android Auto's own signature permission for exactly that.
    // Not exported either way: API 33+ says so with a flag, older versions with a permission
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun closeReceiver() {
        XposedBridge.hookAllConstructors(carActivitiesClass(), object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val first = carActivities == null
                carActivities = param.thisObject
                if (!first) return
                val context = (AndroidAppHelper.currentApplication() ?: bridgeContext()) ?: return
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        @Suppress("DEPRECATION")
                        val app = intent.getParcelableExtra<ComponentName>(EXTRA_COMPONENT) ?: return
                        safely("close app", track = false) { finishCarScreens(carActivities ?: return@safely, app) }
                    }
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    context.registerReceiver(receiver, IntentFilter(ACTION_CLOSE), Context.RECEIVER_NOT_EXPORTED)
                } else {
                    context.registerReceiver(receiver, IntentFilter(ACTION_CLOSE), NOT_EXPORTED_PERMISSION, null)
                }
            }
        })
    }

    // What jwz.av ("stopCarActivityManager") does, for hidden screens too: jwz.u holds a display set per car (jwl),
    // whose f is a multimap giving the screens (jwe) of a component. A started one (H) is stopped the way av
    // stops it (y with a null argument); one an app in front of it covers isn't started, so av skips it, and is
    // finished instead (l, finishManager: out of its task and unbound). (18.2: jme.av with jlq and jlk.)
    private fun finishCarScreens(carActivities: Any, app: ComponentName) = synchronized(carActivities) {
        val screen = carScreenClass()
        val stop = methodBySig(screen, "y", Void.TYPE, screen)
            ?: error("no car screen stop method on ${screen.name}")
        val displays = fieldValue(carActivities, "u", Map::class.java) as? Map<*, *> ?: return@synchronized
        for (display in displays.values) {
            val holder = display ?: continue
            // The display's screen multimap is the field whose type answers any key with a collection
            val screensField = fieldByHint(holder.javaClass, "f") { f ->
                f.type.declaredMethods.any {
                    it.parameterCount == 1 && it.parameterTypes[0].isAssignableFrom(ComponentName::class.java) &&
                        Collection::class.java.isAssignableFrom(it.returnType)
                }
            } ?: continue
            val multimap = screensField.get(holder) ?: continue
            val screens = invokeBySig(
                multimap, "f", Collection::class.java, listOf(Any::class.java), app,
            ) as? Collection<*> ?: continue
            for (manager in screens.toList()) {
                if (manager == null) continue
                if (invokeBySig(manager, "H", Boolean::class.javaPrimitiveType!!) == true) {
                    stop.invoke(manager, null)
                } else {
                    invokeBySig(manager, "l", Void.TYPE)
                }
            }
        }
    }

    private var module: Context? = null

    // AA Next's own package, for its strings and icons inside Android Auto
    private fun moduleContext(context: Context) =
        module ?: context.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY).also { module = it }

    // opPackageName arrived in Android 10; the package name answers the same question before that
    private fun Context.callerName() = if (Build.VERSION.SDK_INT >= 29) opPackageName else packageName

    // How the settings reach the hooks. XSharedPreferences reads the module's own file, which works only
    // where the framework injects the module into its own app and shares that file (Vector does). LSPosed
    // injects only the apps in a module's scope and never the module itself, so its shared file stays
    // empty; there the bridge answers, asking AA Next's own app, which is a plain app every framework can
    // serve. It's read once per process, like the file was: settings changes ask for an Android Auto
    // restart either way
    private fun loadPrefs(): SharedPreferences {
        val shared = XSharedPreferences(BuildConfig.APPLICATION_ID, Prefs.FILE)
        if (shared.file.canRead()) return shared
        val context = bridgeContext()
        return try {
            context?.contentResolver?.call(AndroidAutoBridge.URI, AndroidAutoBridge.PREFS, null, null)
                ?.let { Prefs.FromBridge(it) } ?: Prefs.empty
        } catch (t: Throwable) {
            log("bridge prefs failed: $t (${context?.callerName()})")
            Prefs.empty
        }
    }

    @Volatile private var packageContext: Context? = null

    // A context for the hooks that must work before any application exists, and for status reports. The
    // system context is made early in every process, but it calls as "android", and the provider call is
    // refused before it arrives because "android" is not one of Android Auto's packages. A package context
    // for Android Auto inherits that attribution, so it is replaced with Android Auto's package and this
    // process's uid. Cached because every caller would otherwise rebuild it and log again
    private fun bridgeContext(): Context? {
        AndroidAppHelper.currentApplication()?.let { return it }
        packageContext?.let { return it }
        return try {
            val thread = XposedHelpers.callStaticMethod(XposedHelpers.findClass("android.app.ActivityThread", cl), "currentActivityThread")
            val system = XposedHelpers.callMethod(thread, "getSystemContext") as Context
            val context = system.createPackageContext(GEARHEAD, Context.CONTEXT_IGNORE_SECURITY)
            try {
                // XposedHelpers.newInstance infers the parameter types from the arguments, and the
                // attribution tag is null, so the constructor is picked by its signature instead
                val constructor = XposedHelpers.findConstructorExact(
                    XposedHelpers.findClass("android.content.AttributionSource", cl),
                    Int::class.javaPrimitiveType, String::class.java, String::class.java,
                )
                XposedHelpers.setObjectField(
                    context, "mAttributionSource",
                    constructor.newInstance(android.os.Process.myUid(), GEARHEAD, null),
                )
            } catch (t: Throwable) {
                log("bridge prefs: could not name the caller: $t")
            }
            log("bridge prefs: calling as ${context.callerName()}")
            packageContext = context
            context
        } catch (t: Throwable) {
            log("bridge prefs: no context: $t")
            null
        }
    }

    // Tells AA Next the module runs in Android Auto, and which version, for the welcome screen's check. Only from
    // :provider, the process that check starts, once its Application exists.
    private fun reportLoaded() = Thread {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var app = AndroidAppHelper.currentApplication()
        while (app == null && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(100)
            app = AndroidAppHelper.currentApplication()
        }
        val context = app ?: bridgeContext()
        if (context == null) {
            log("report: no context for the loaded report")
            return@Thread
        }
        safely("report", track = false) {
            context.contentResolver.call(AndroidAutoBridge.URI, AndroidAutoBridge.LOADED, BuildConfig.VERSION_NAME, null)
            log("report: loaded ${BuildConfig.VERSION_NAME} via ${context.callerName()}")
        }
    }.start()

    // Sends the hook results to AA Next's status screen: once when they're installed, then again after a
    // start-up wait so the hooks that have already done something show their counters too.
    private fun reportStatus(processName: String) = Thread {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var app = AndroidAppHelper.currentApplication()
        while (app == null && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(100)
            app = AndroidAppHelper.currentApplication()
        }
        val context = app ?: bridgeContext()
        if (context == null) {
            log("status: no context for $processName")
            return@Thread
        }
        val version = try {
            context.packageManager.getPackageInfo(GEARHEAD, 0).versionName.orEmpty()
        } catch (_: Throwable) {
            ""
        }
        fun send() = safely("status", track = false) {
            context.contentResolver.call(AndroidAutoBridge.URI, AndroidAutoBridge.STATUS, Status.report(processName, version), null)
            logOnce("status: reported $processName via ${context.callerName()}")
        }
        send()
        Thread.sleep(20_000)
        send()
    }.apply { isDaemon = true }.start()

    // Takes the phone screen's end of its link from AA Next and pipes it to the head unit server. The server starts a
    // moment after it's asked to, so a refused connection is retried. Nothing else is: Android Auto parks every
    // connection it accepted with no timeout, so a second one would strand.
    private fun linkPhoneScreen(context: Context) {
        val link = try {
            context.contentResolver.openFileDescriptor(PhoneScreen.LINK, "rw") ?: return
        } catch (e: Exception) {
            log("phone screen link: $e")
            return
        }
        val deadline = SystemClock.elapsedRealtime() + PHONE_SCREEN_START_MS
        var socket: Socket
        while (true) {
            socket = Socket()
            try {
                socket.connect(InetSocketAddress(PhoneScreen.HOST, PhoneScreen.PORT), 2000)
                break
            } catch (e: ConnectException) {
                socket.close()
                if (SystemClock.elapsedRealtime() > deadline) {
                    log("phone screen: the head unit server didn't start")
                    link.close()
                    return
                }
                Thread.sleep(300)
            }
        }
        socket.tcpNoDelay = true
        // Either side ending ends both; a shutdown wakes the read still blocked on the link
        val end = {
            runCatching { socket.close() }
            runCatching { Os.shutdown(link.fileDescriptor, OsConstants.SHUT_RDWR) }
            runCatching { link.close() }
        }
        Thread {
            runCatching { FileInputStream(link.fileDescriptor).copyTo(socket.getOutputStream(), 1 shl 16) }
            end()
        }.start()
        runCatching { socket.getInputStream().copyTo(FileOutputStream(link.fileDescriptor), 1 shl 16) }
        end()
    }

    // Android Auto marks every phone app immersive (off with isImmersiveApp), which runs it in the full-screen
    // IMMERSIVE area and hides the rail until a swipe. Not immersive, a phone app runs in the normal app area
    // beside the rail, like any Android Auto app. The app entry's constructor takes
    // (appKey, category, parkedOnly, immersive, native), so clear immersive whenever native is set.
    private fun keepRailBesidePhoneApps() {
        val bool = Boolean::class.javaPrimitiveType
        val appInfo = appEntryClass()
        val constructors = appInfo.declaredConstructors.filter {
            it.parameterCount == 5 && it.parameterTypes[2] == bool && it.parameterTypes[3] == bool && it.parameterTypes[4] == bool
        }
        if (constructors.isEmpty()) error("no projection app entry constructor on ${appInfo.name}")
        for (constructor in constructors) {
            XposedBridge.hookMethod(constructor, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args[4] == true) param.args[3] = false // isNativeApp -> not isImmersiveApp
                }
            })
        }
        log("phone apps: ${constructors.size} entry constructors on ${appInfo.name}")
    }

    // The 18.3 launcher is Car App Library based (ofo). h() offers Car Optimized Apps (ofo.f), Entertainment Apps
    // (ofo.h, Google's Play Games tab, empty without a Play Games library) and, when adya.j(), Phone Apps (ofo.g,
    // every launcher app). The phone tab asks the phone screen for native focus when opened, which ends projection,
    // so ofo.a(List) is hooked: the entertainment grid is emptied and every launcher app missing from Android Auto's
    // phone grid is appended, built as ogc(ofr.b(off), false) and left to Android Auto to draw. The car tab keeps
    // Android Auto's own car-optimized list. (18.2: nts/ntq/ntp and TabTemplateInternal.)
    // odq.c loads an app label and casts the result to String. Phone apps added to the launcher can have a styled
    // label (SpannedString), so that cast throws while the Phone Apps grid is being built. Return the plain text
    // instead; the OEM exit entry keeps its own label path. (18.2: nzt had the same cast.)
    private fun hookAppLabels() {
        val oemExit = ComponentName(GEARHEAD, "com.google.android.projection.gearhead.oem.OEMExitService")
        val infoClass = appInfoClass()
        val cachedLabel = methodBySig(infoClass, "c", String::class.java)
            ?: error("no app label method on ${infoClass.name}")
        XposedBridge.hookMethod(cachedLabel, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val self = param.thisObject
                val component = fieldValue(self, "a", ComponentName::class.java) as? ComponentName ?: return
                if (component == oemExit) return
                val cached = fieldValue(self, "h", String::class.java) as? String
                if (cached != null) {
                    param.result = cached
                    return
                }
                try {
                    invokeBySig(self, "e", Void.TYPE)
                } catch (_: Throwable) {
                    // Fall through to the package-level label below; a failed component lookup must not restore
                    // the String cast that this hook exists to avoid.
                }
                val pm = fieldValue(self, "d", PackageManager::class.java) as? PackageManager
                val info = fieldValue(self, "e", ComponentInfo::class.java) as? ComponentInfo
                val pkg = fieldValue(self, "f", PackageInfo::class.java) as? PackageInfo
                val label = runCatching {
                    if (pm == null) null else info?.loadLabel(pm)
                        ?: pkg?.applicationInfo?.loadLabel(pm)
                        ?: pm.getApplicationLabel(pm.getApplicationInfo(component.packageName, 0))
                }.getOrNull()
                // Never let the stock cast run: a missing label still gets a plain String.
                val text = label?.toString() ?: component.packageName
                setFieldValue(self, "h", String::class.java, text)
                param.result = text
            }
        })
        log("app labels: styled labels are flattened to text")
    }

    private fun hookLauncherTabs() {
        // Install this before the grid hook: if it fails, leave the native launcher list alone instead of
        // building a grid that crashes on a styled label. Its failure must not take this list hook with it.
        safely("app labels") { hookAppLabels() }
        val launcher = launcherTabsClass()
        val build = methodBySig(launcher, "a", null, List::class.java)
            ?: error("no launcher list method on ${launcher.name}")
        XposedBridge.hookMethod(build, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val model = param.thisObject
                val tab = fieldValue(model, "j", String::class.java) as? String ?: return
                if (tab == "ENTERTAINMENT_APPS_ID") {
                    param.args[0] = emptyList<Any>()
                    return
                }
                // Use the tab id, not the list's identity: the pinned-apps hook may already have replaced the
                // argument with a sorted copy before this hook runs.
                if (tab != "ALL_PHONE_APPS_ID") return
                val native = param.args[0] as? List<*> ?: return
                param.args[0] = phoneGrid(native)
                Status.used("all phone apps")
            }
        })
        Status.installed("all phone apps", "phone apps tab")
        log("launcher tabs: Entertainment dropped, Phone Apps shows every launcher app, car tab left alone")
    }

    // Android Auto's own Phone Apps list already has the right categories and parked-only flags, and it includes
    // the apps that opt in with CATEGORY_CAR_LAUNCHER. Keep it, and append any launcher app it is missing (the old
    // 18.2 code started from Android Auto's native list for the same reason). Pinned apps are ordered by
    // hookPinnedApps as well, whichever hook runs first.
    private fun phoneGrid(native: List<*>): List<*> {
        val extras = phoneGridItems() ?: return sortByPinned(native)
        val present = native.mapNotNull { appPackage(it) }.toSet()
        val added = extras.filter { appPackage(it) !in present }
        if (added.isNotEmpty()) {
            logOnce("phone apps: ${added.size} launcher apps added to Android Auto's ${native.size}")
        }
        return sortByPinned(native + added)
    }

    private fun appPackage(item: Any?): String? = runCatching {
        val base = fieldValue(item ?: return null, "a", launcherItemBaseClass()) ?: return null
        val app = fieldValue(base, "c", appEntryClass()) ?: return null
        (invokeBySig(app, "a", ComponentName::class.java) as ComponentName).packageName
    }.getOrNull()

    // A taskbar shortcut for a Car App Library media app sends one of the playback-view actions with the app's media
    // component. Android Auto's media interceptor (nax in 18.3) answers that by launching the app's phone launcher
    // intent, which is why Spotify opens its phone UI instead of its Car App Library UI. For a package that ships a
    // MEDIA CarAppService the launch is pointed at that service; the media processor (nay.d) then rewrites it to
    // Android Auto's media host (nzy.f) and carries the service in GH.ComponentExtra, which is what the car UI binds.
    // The rail's recent items launch a bare Intent with the phone activity (pao.b), so hotseat clicks are flagged
    // around opz.onClick and get the same treatment. YouTube has no MEDIA CarAppService and keeps its launch.
    private val railClick = ThreadLocal<Boolean>()

    private fun hookMediaAppLaunches() {
        // The synthetic hotseat click listener switches on its int case field: cases 9-11 are the rail's
        // hotseat item clicks, which read the current item directly. The click runs synchronously, so a
        // thread-local flag covers the launch it makes.
        val clicker = hotseatClickerClass()
        val onClick = methodBySig(clicker, "onClick", Void.TYPE, View::class.java)
            ?: error("no hotseat click method on ${clicker.name}")
        XposedBridge.hookMethod(onClick, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (intFieldValue(param.thisObject, "\$cid") in 9..11) railClick.set(true) else railClick.remove()
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                railClick.remove()
            }
        })
        val options = carOptionsClass()
        val contextClass = projectionContextClass()
        val launch = methodBySig(contextClass, "k", Void.TYPE, Intent::class.java, options)
            ?: error("no projection launch method on ${contextClass.name}")
        // Disabled on 18.3.665004: binding Spotify's CarAppLibrary service crashes its session start
        // (ClassCastException in its Mobius loop, crash-looping every few seconds) with this Android
        // Auto build's session params, while the stock legacy MediaBrowserService path works. Leave
        // launches unstamped so AA uses its registry path, as it did while this hook failed to install.
        XposedBridge.hookMethod(launch, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                logOnce("media app launches: rewrite disabled on 665004 (CarAppLibrary session crash)")
            }
        })
        log("media app launches: disabled on 665004 (CarAppLibrary session crash)")
    }

    // 18.3.665004 discovers a media app's Car App Library service next to its MediaBrowserService and binds
    // both. Spotify's AndroidAutoService crashes its own session start on that bind (ClassCastException in
    // fsk.start, every few seconds), while the legacy MediaBrowserService path works. Hiding the service
    // from Android Auto's Car App queries keeps Spotify on the media browser path it handled before the
    // update. The component stays installed; only Android Auto's lookup skips it.
    private fun hideSpotifyCarAppService() {
        val filter = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val intent = param.args.firstOrNull() as? Intent ?: return
                if (intent.action != CAR_APP_SERVICE && intent.action != SHOW_MEDIA_PLAYBACK) return
                val services = param.result as? List<*> ?: return
                val kept = services.filterNot { info ->
                    val service = (info as? ResolveInfo)?.serviceInfo ?: return@filterNot false
                    service.packageName == SPOTIFY && service.name == SPOTIFY_CAR_APP
                }
                if (kept.size == services.size) return
                param.result = kept
                logOnce("spotify: hid the Car App service from ${intent.action}")
            }
        }
        val pm = XposedHelpers.findClass("android.app.ApplicationPackageManager", cl)
        XposedBridge.hookAllMethods(pm, "queryIntentServices", filter)
        XposedBridge.hookAllMethods(pm, "queryIntentServicesAsUser", filter)
        log("spotify: Car App Library service hidden, media browser path kept")
    }

    // The service Android Auto itself launches for a Car App Library media app, found from the app's manifest rather
    // than from Android Auto's registry, which also lists legacy MediaBrowserServices for the same package. The target
    // must be that service: a package's phone activity is never treated as its car media entry point.
    private val mediaCarAppCache = HashMap<String, List<ComponentName>>()

    private fun mediaCarAppForPackage(packageName: String): ComponentName? =
        mediaCarApps(packageName).firstOrNull()

    private fun mediaCarApps(packageName: String): List<ComponentName> {
        if (packageName == GEARHEAD) return emptyList()
        synchronized(mediaCarAppCache) { mediaCarAppCache[packageName] }?.let { return it }
        val found = runCatching {
            // The app context is the normal source, but it is still absent during start-up; the bridge
            // context is Android Auto's package and can query its installed services at any time
            val context = bridgeContext() ?: error("no context")
            val query = Intent("androidx.car.app.CarAppService")
                .setPackage(packageName)
                .addCategory("androidx.car.app.category.MEDIA")
            context.packageManager.queryIntentServices(query, 0).mapNotNull { info ->
                val service = info.serviceInfo ?: return@mapNotNull null
                ComponentName(service.packageName, service.name)
            }
        }.getOrElse {
            log("media app lookup failed: $packageName: $it")
            emptyList()
        }
        // Only a found service is cached: a missing context or a refused query must be able to succeed on the
        // next launch, and a package without one is cheap to ask again
        if (found.isNotEmpty()) {
            synchronized(mediaCarAppCache) { mediaCarAppCache[packageName] = found }
            logOnce("media app service: $packageName -> ${found.joinToString { it.flattenToShortString() }}")
        } else {
            // A miss is the interesting case for a launch that still opens the phone UI, so name the package
            // once instead of leaving only the successful lookups in the log
            logOnce("media app service: $packageName -> none")
        }
        return found
    }

    // Fallback entries for launcher apps Android Auto's Phone Apps list doesn't include. off is an app entry:
    // (component, category, parkedOnly, immersive, native), with ofc.OTHER as the category. ofr.b builds the item
    // Android Auto draws and returns null when the package has no version name, so fall back to ofr's own constructor
    // with the icon and label from PackageManager. ogc pairs an item with its notification badge. Construction is
    // cached per process; it costs one PackageManager lookup per app, so it must not run on every template build.
    @Volatile private var phoneGridItems: List<Any>? = null

    private fun phoneGridItems(): List<Any>? {
        phoneGridItems?.let { return it }
        val items = runCatching {
            val context = AndroidAppHelper.currentApplication() ?: bridgeContext()
            if (context == null) return null
            val entryClass = appEntryClass()
            val category = categoryClass()
            // R8 renames the enum constants (18.3: a..g); only the name string passed to the enum constructor keeps
            // "OTHER". Pick the constant by its public int id instead, which is 0 for OTHER in every build.
            val categoryId = fieldByHint(category, null, Int::class.javaPrimitiveType) { Modifier.isPublic(it.modifiers) }
                ?: error("no category id field on ${category.name}")
            categoryId.isAccessible = true
            val other = category.declaredFields.firstOrNull { field ->
                Modifier.isStatic(field.modifiers) && field.type == category &&
                    runCatching { categoryId.getInt(field.get(null)) == 0 }.getOrDefault(false)
            }?.also { it.isAccessible = true }?.get(null)
                ?: error("no OTHER category on ${category.name}")
            val bool = Boolean::class.javaPrimitiveType!!
            val appConstructor = entryClass.declaredConstructors.firstOrNull {
                it.parameterCount == 5 && it.parameterTypes[0] == ComponentName::class.java &&
                    it.parameterTypes[1] == category && it.parameterTypes[2] == bool &&
                    it.parameterTypes[3] == bool && it.parameterTypes[4] == bool
            } ?: error("no entry constructor on ${entryClass.name}")
            val item = appLauncherItemClass()
            val withStatus = withStatusClass()
            val withBadge = withStatus.declaredConstructors.firstOrNull {
                it.parameterCount == 2 && it.parameterTypes[0] == launcherItemBaseClass() &&
                    it.parameterTypes[1] == bool
            } ?: error("no item-with-status constructor on ${withStatus.name}")
            val iconClass = XposedHelpers.findClass("com.google.android.apps.auto.components.graphics.icon.GhIcon", cl)
            val itemConstructor = item.declaredConstructors.firstOrNull {
                it.parameterCount == 4 && it.parameterTypes[0] == entryClass && it.parameterTypes[1] == iconClass &&
                    it.parameterTypes[2] == String::class.java && it.parameterTypes[3] == Int::class.javaPrimitiveType
            } ?: error("no launcher item constructor on ${item.name}")
            val seen = HashSet<String>()
            var fallbacks = 0
            val infos = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
            )
            val built = infos.mapNotNull { info ->
                val component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                if (!seen.add(component.packageName)) return@mapNotNull null
                val entry = runCatching { appConstructor.newInstance(component, other, false, false, true) }.getOrNull()
                    ?: return@mapNotNull null
                val app = runCatching { invokeStaticBySig(item, "b", item, listOf(entryClass), entry) }.getOrNull()
                    ?: runCatching {
                        // Some labels are SpannedStrings, which AA's own factory casts to String and crashes on
                        val icon = invokeStaticBySig(iconClass, "j", iconClass, listOf(ComponentName::class.java), component)
                        val label = context.packageManager.getApplicationLabel(
                            context.packageManager.getApplicationInfo(component.packageName, 0),
                        ).toString()
                        itemConstructor.newInstance(entry, icon, label, -1)
                    }.onFailure { fallbacks++ }.getOrNull()
                app?.let { runCatching { withBadge.newInstance(it, false) }.getOrNull() }
            }
            log("phone apps: ${built.size} apps" + if (fallbacks == 0) "" else " ($fallbacks without a version name)")
            built
        }.onFailure {
            Status.failed("all phone apps", it)
            log("phone apps: could not build the phone apps grid: $it")
        }.getOrNull()
        if (items != null) {
            phoneGridItems = items
            Status.installed("all phone apps", "${items.size} apps")
        }
        return items
    }

    // Phone apps get their own density from the car's screen size and dpi: ktp.p is the static method that computes
    // it from the car's DrawingSpec (18.2 inlined the same math in otu.A; 664604 moved it into the AppFunctions
    // schema factory). Scale its answer rather than replace it, so one setting suits every car.
    private fun hookPhoneAppDensity(percent: Int) {
        val densityCalculator = densityClass()
        val drawingSpec = XposedHelpers.findClass("com.google.android.gms.car.DrawingSpec", cl)
        val density = densityCalculator.declaredMethods.firstOrNull {
            Modifier.isStatic(it.modifiers) && it.returnType == Int::class.javaPrimitiveType &&
                it.parameterCount == 2 && it.parameterTypes[0] == drawingSpec
        } ?: error("no phone app density method on ${densityCalculator.name}")
        XposedBridge.hookMethod(density, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                param.result = (param.result as Int) * percent / 100
            }
        })
        log("phone app size: ${density.name} scaled to $percent%")
        Status.installed("phone app size", "$percent%")
    }

    // ofo.a builds every launcher tab's grid from a list of ogc (an item plus its notification badge; ogc.a is the
    // ogb item, ogb.c the off app entry, off.a() its component). Pinned apps go first, in the order they were pinned;
    // sortedBy is stable, so the rest keep Android Auto's order. hookLauncherTabs sorts the phone grid it builds
    // itself (its hook may run before or after this one), so this hook only has to cover the car tab. (18.2: nts.a
    // with nuf/nue/nti.)
    @Volatile private var pinnedApps: List<String> = emptyList()

    private fun hookPinnedApps(pinned: List<String>) {
        pinnedApps = pinned
        val launcher = launcherTabsClass()
        val build = methodBySig(launcher, "a", null, List::class.java)
            ?: error("no launcher list method on ${launcher.name}")
        XposedBridge.hookMethod(build, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val apps = param.args[0] as? List<*> ?: return
                param.args[0] = sortByPinned(apps)
            }
        })
        log("pinned apps: ${launcher.name}.${build.name} orders ${pinned.size} pinned packages first")
        Status.installed("pinned apps", "${pinned.size} package${if (pinned.size == 1) "" else "s"} pinned")
    }

    private fun sortByPinned(apps: List<*>): List<*> {
        if (pinnedApps.isEmpty()) return apps
        return apps.sortedBy { item ->
            val pkg = appPackage(item)
            if (pkg == null) pinnedApps.size else pinnedApps.indexOf(pkg).let { i -> if (i < 0) pinnedApps.size else i }
        }
    }

    // oft.e builds the launcher's Google Assistant shortcut tiles, keyed by a fake component package. Its result is
    // an immutable zws list, so rebuild it through zws's builder (zws.j(n) -> zwn, zwn.i(item), zwn.h() -> zws).
    // (18.2: ntw.e.)
    private fun hookAssistantTiles() {
        val hidden = setOf("NewsAssistantAction", "WeatherAssistantAction")
        val factory = assistantClass()
        val tileMethod = factory.declaredMethods.firstOrNull {
            Modifier.isStatic(it.modifiers) && it.parameterCount == 2 &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType && List::class.java.isAssignableFrom(it.returnType)
        } ?: error("no assistant tile method on ${factory.name}")
        val list = tileMethod.returnType
        XposedBridge.hookMethod(tileMethod, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val tiles = (param.result as? List<*>) ?: return
                val kept = tiles.filter {
                    val tile = it ?: return@filter false
                    val app = fieldValue(tile, "c", appEntryClass()) ?: return@filter false
                    val component = invokeBySig(app, "a", ComponentName::class.java) as? ComponentName
                        ?: return@filter false
                    component.packageName !in hidden
                }
                if (kept.size == tiles.size) return
                // Rebuild through the immutable list's own Iterable factory instead of its mutable builder;
                // "n" is the order-preserving copy (the other Iterable factory sorts)
                param.result = invokeStaticBySig(
                    list, "n", list, listOf(Iterable::class.java), kept,
                )
            }
        })
        log("assistant tiles: News and Weather dropped via ${factory.name}.${tileMethod.name}")
    }

    // rzv is the app default manager; a(ofc) and b(ofc) are what everything asks for the default per category.
    // ofc.h is the category id: 1 navigation, 3 media. (18.2: rmh with ntf.)
    private fun hookDefaultApps() {
        val chosen = mapOf(1 to Prefs.DEFAULT_NAV, 3 to Prefs.DEFAULT_MEDIA)
            .mapValues { ComponentName.unflattenFromString(prefs.getString(it.value, "").orEmpty()) }
            .filterValues { it != null }
        if (chosen.isEmpty()) {
            Status.off("default apps", "No default apps set")
            return
        }
        val hook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val category = intFieldValue(param.args[0], "h")
                chosen[category]?.let {
                    param.result = it
                    logOnce("default apps: category $category -> ${it.flattenToShortString()}")
                    Status.used("default apps")
                }
            }
        }
        val manager = defaultAppManagerClass()
        val category = categoryClass()
        val methods = manager.declaredMethods.filter {
            Modifier.isPublic(it.modifiers) && it.parameterCount == 1 &&
                it.parameterTypes[0] == category && it.returnType == ComponentName::class.java
        }
        if (methods.isEmpty()) error("no default app lookup on ${manager.name}")
        for (method in methods) XposedBridge.hookMethod(method, hook)
        log("default apps: ${chosen.size} overrides on ${manager.name} (" +
            methods.joinToString { it.name } + ") " + chosen.entries.joinToString { "${it.key}=${it.value?.flattenToShortString()}" })
        Status.installed("default apps", "${chosen.size} override(s)")
    }

    // Every notification the car shows enters as a stream item: sbc (the "GH.StreamItemManager") posts it into the
    // centre's list through m. That covers the centre and the heads-up stream. Calls and media are separate views
    // that never post here, so what reaches it is navigation (kept) plus third-party notifications and SMS/IM
    // (muted). odd.J is the item's type; aaqg keeps its constant names at runtime, so the kept types are
    // CALL/RECENT_CALL/MEDIA and the two navigation ones. (18.2: rnn.m with nrf, plus mxp.e for conversations,
    // which 18.3 dropped.)
    private fun hookNotifications() {
        val keep = setOf("CALL", "RECENT_CALL", "MEDIA", "NAV_NOTIFICATION_NORMAL", "NAV_NOTIFICATION_HERO")
        val manager = streamManagerClass()
        val post = manager.declaredMethods.firstOrNull {
            !Modifier.isStatic(it.modifiers) && it.parameterCount == 2 &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType && it.returnType == Void.TYPE
        } ?: error("no stream item post method on ${manager.name}")
        XposedBridge.hookMethod(post, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val item = param.args[0] ?: return
                val type = enumCall(item, "J") ?: return
                if (type.name !in keep) param.result = null
            }
        })
        log("notifications: only calls and navigation reach the stream (${manager.name}.${post.name})")
    }

    // Runs in system_server. A preinstalled Android Auto has Google's privileged allowlist and the car projection role,
    // but microG ROMs ship none, and a Play Store copy's projection dies at its car setup's blocked background start.
    // Every permission check ends in one of these two methods, so they answer for what a preinstalled copy gets.
    private fun hookSystemAccess(cl: ClassLoader) {
        val localServices = XposedHelpers.findClass("com.android.server.LocalServices", cl)
        val pmiClass = XposedHelpers.findClass("android.content.pm.PackageManagerInternal", cl)
        val packageForUid = XposedHelpers.findMethodExact(pmiClass, "getPackage", Int::class.javaPrimitiveType)
        fun isGearhead(uid: Int): Boolean {
            val pmi = XposedHelpers.callStaticMethod(localServices, "getService", pmiClass) ?: return false
            val pkg = packageForUid.invoke(pmi, uid) ?: return false
            return XposedHelpers.callMethod(pkg, "getPackageName") == GEARHEAD
        }
        val grant = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.result == PackageManager.PERMISSION_GRANTED) return
                if (param.args.none { it is String && it in SYSTEM_GRANTS }) return
                val uid = param.args[0] as? Int
                if (if (uid != null) isGearhead(uid) else GEARHEAD in param.args) {
                    param.result = PackageManager.PERMISSION_GRANTED
                }
            }
        }
        val pms = XposedHelpers.findClass("com.android.server.pm.permission.PermissionManagerService", cl)
        XposedBridge.hookAllMethods(pms, "checkPermission", grant)
        XposedBridge.hookAllMethods(pms, "checkUidPermission", grant)

        // The car connection registers the car with CompanionDeviceManager, which skips its confirmation dialog only
        // for a holder of the car projection role and then adds the app to that role. The role controller refuses
        // any app that isn't a system app, so make system_server see Android Auto as holder and the add succeed.
        val roleManager = XposedHelpers.findClass("android.app.role.RoleManager", cl)
        XposedBridge.hookAllMethods(roleManager, "getRoleHoldersAsUser", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val holders = param.result as? List<*> ?: return
                if (param.args[0] == PROJECTION_ROLE && GEARHEAD !in holders) param.result = holders + GEARHEAD
            }
        })
        XposedBridge.hookAllMethods(roleManager, "addRoleHolderAsUser", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args[0] != PROJECTION_ROLE || param.args[1] != GEARHEAD) return
                @Suppress("UNCHECKED_CAST")
                val callback = param.args[5] as Consumer<Boolean>
                (param.args[4] as Executor).execute { callback.accept(true) }
                param.result = null
            }
        })

        // The role also grants its runtime permissions (phone, SMS, contacts, mic, location...) by default, so Android
        // Auto never asks for them and runs half broken without them. Grant them the same way after boot and whenever
        // it's installed or updated, leaving alone any the user already allowed or denied.
        XposedBridge.hookAllMethods(
            XposedHelpers.findClass("com.android.server.am.ActivityManagerService", cl), "systemReady",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val context = XposedHelpers.getObjectField(param.thisObject, "mContext") as Context
                    grantRolePermissions(context, Process.myUserHandle())
                    val installed = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
                        addDataScheme("package")
                        addDataSchemeSpecificPart(GEARHEAD, PatternMatcher.PATTERN_LITERAL)
                    }
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(c: Context, intent: Intent) = grantRolePermissions(
                            context, UserHandle.getUserHandleForUid(intent.getIntExtra(Intent.EXTRA_UID, 0))
                        )
                    }
                    XposedHelpers.callMethod(context, "registerReceiverForAllUsers", receiver, installed, null, null)
                }
            })
        log("granting Android Auto its preinstalled system access")
    }

    private fun grantRolePermissions(context: Context, user: UserHandle) {
        val pm = context.packageManager
        for (permission in ROLE_RUNTIME_GRANTS) {
            try {
                val flags = XposedHelpers.callMethod(pm, "getPermissionFlags", permission, GEARHEAD, user) as Int
                if (flags and USER_CHOICE_FLAGS != 0) continue
                XposedHelpers.callMethod(pm, "grantRuntimePermission", GEARHEAD, permission, user)
            } catch (_: Throwable) {
                // Not installed for this user, or a permission this version doesn't request
            }
        }
    }

    private fun safely(what: String, track: Boolean = true, block: () -> Unit) {
        try {
            block()
            if (track) Status.installed(what)
        } catch (t: Throwable) {
            if (track) Status.failed(what, t)
            log("$what hook failed: $t\n${Log.getStackTraceString(t)}")
        }
    }

    private fun log(msg: String) = XposedBridge.log("AANext: $msg")

    companion object {
        const val GEARHEAD = "com.google.android.projection.gearhead"
        const val PHONE_SCREEN_SERVER = "com.google.android.projection.gearhead.companion.DeveloperHeadUnitNetworkService"
        const val PHONE_SCREEN_START_MS = 15_000L
        const val DEVELOPER_SERVER_CONNECTION = 3
        const val USB_ACCESSORY_DETACHED = "android.hardware.usb.action.USB_ACCESSORY_DETACHED"
        // Logged by the class every Phenotype flag is read through (xub in 18.3.165004, xfj in earlier builds)
        const val PHENOTYPE_INVALID_FLAG = "Invalid Phenotype flag value for flag "
        // Logged by the class that applies the frame rate (jkv in 18.2), and the cap AA Next puts on it
        const val FRAME_RATE_LOG = "setFrameRateRestriction(%s)"
        const val FRAME_RATE_CAP = 30
        const val APP_LAUNCHER = "com.google.android.projection.gearhead.system.applauncher.GhAppLauncherService"
        const val CAR_REGION_ID = "com.google.android.gms.car.display.CarRegionId"
        const val RECENTS_HOST = "com.google.android.apps.auto.components.hvac.HvacCarActivityService"
        const val MEDIA_HOST = "com.google.android.projection.gearhead.media.MediaService"
        const val TEMPLATE_HOST = "com.google.android.projection.gearhead.apphost.TemplateService"
        const val TEMPLATE_NAV_HOST = "com.google.android.projection.gearhead.apphost.TemplateNavigationService"
        // Android Auto's own screens, which aren't apps the user opened
        val NOT_APPS = setOf(
            APP_LAUNCHER, RECENTS_HOST,
            "com.google.android.apps.auto.components.system.navigation.fallback.NavigationFallbackCarActivityService",
            "com.google.android.projection.gearhead.system.ProjectionTrampolineFallbackService",
        )
        // The playback-view actions mpf answers by opening an app's phone UI; mpm.e matches the unprefixed one too
        val MEDIA_ACTIONS = setOf(
            "androidx.car.app.media.action.SHOW_MEDIA_PLAYBACK",
            "androidx.car.app.media.MEDIA_SHOW_PLAYBACK_VIEW",
            "MEDIA_SHOW_PLAYBACK_VIEW",
        )
        const val EXTRA_RECENTS = "io.github.rushiranpise.aanext.RECENTS"
        const val RECENTS_TAG = "aanext.recents"
        const val CAR_APP_SERVICE = "androidx.car.app.CarAppService"
        const val SHOW_MEDIA_PLAYBACK = "androidx.car.app.media.action.SHOW_MEDIA_PLAYBACK"
        const val SPOTIFY = "com.spotify.music"
        const val SPOTIFY_CAR_APP = "com.spotify.carapplibrary.androidauto.AndroidAutoService"
        const val ACTION_CLOSE = "io.github.rushiranpise.aanext.CLOSE_CAR_APP"
        const val EXTRA_COMPONENT = "component"
        const val NOT_EXPORTED_PERMISSION = "com.google.android.projection.gearhead.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        val RAIL_ICON = android.graphics.Color.rgb(0xE8, 0xEA, 0xED)
        const val ANIMATION_PARAMS = "com.google.android.gms.car.animation.ProjectionWindowAnimationParams"
        const val SYSTEM_FRAMEWORK = "android"
        const val PROJECTION_ROLE = "android.app.role.SYSTEM_AUTOMOTIVE_PROJECTION"
        const val GMS_PACKAGE = "com.google.android.gms"
        // Play Services' log upload services: Clearcut, usage reporting, the older PlayLog, and client telemetry
        // (IClientTelemetryService and its notification and throttling variants). Matched by suffix so the
        // vendor-renamed actions of a renamed microG match too.
        val TELEMETRY_SERVICES = listOf(
            ".clearcut.service.START", ".usagereporting.service.START", ".playlog.service.START",
            ".common.telemetry.service.START", ".common.telemetry.notification.service.START",
            ".common.telemetry.throttling.service.START",
        )
        const val CHIMERA_SCHEME = "chimera-action"
        // Content provider authorities of Play Services, its Services Framework, and the Services Framework's settings
        val GMS_AUTHORITIES = listOf("com.google.android.gms", "com.google.android.gsf", "com.google.settings")
        // SHA-1s of Google signing keys missing from microG's list: Google Maps' second key (APKMirror lists 3891... and
        // 58e1... as Maps signatures; microG has only the first)
        val GOOGLE_KEYS_MICROG_MISSES = setOf("58e1c4133f7441ec3d2c270270a14802da47ba0e")
        const val GMS_GET_TOKEN = "com.google.android.gms.auth.GetToken"
        const val SENSOR_DRIVING_STATUS = 11
        const val FUSED_PARKING_LOG = "Fused parking state changed to %b"
        const val PHONE_APPS_FILTER = "CradleFeature__app_launcher_package_list"
        const val FILTER_ALLOW_ALL = 4

        // Periodic timers get a one-day interval rather than 0, which their schedulers would reject.
        // The audio stats collector is only created when its period is above 0 (irk).
        private const val DAY_MS = "86400000"
        // The speeds below which Android Auto's own speed test calls the car parked (1.5 and 0.5 by default). Always
        // parked raises them so no speed is above them; the sensor parcel and the parked fusion hooks stay the main
        // path, this one covers the checks that read the raw speed instead
        val LOCKOUT_FLAGS = mapOf(
            "CarSensorParameters__max_parked_speed_gps_sensor" to "999.0",
            "CarSensorParameters__max_parked_speed_wheel_sensor" to "999.0",
        )
        // Lighter on the phone: Android Auto's own frame rate limits (FrameRateRestrictions), which it otherwise only
        // uses when the phone is severely hot (thermal status 3) or at 15% battery. Below 20 fps the map moves visibly.
        val LIGHTER_FLAGS = mapOf(
            "FrameRateRestrictions__fps_limit_for_power_normal_display_idle" to "20",
            "FrameRateRestrictions__min_thermal_status_for_frame_rate_restrictions" to "2",
            "FrameRateRestrictions__fps_limit_for_power_low_display_idle" to "15",
            "FrameRateRestrictions__fps_limit_for_power_low_display_interactive" to "30",
            "FrameRateRestrictions__use_power_save_mode_for_battery_level" to "true",
        )
        // The car video sizes (xqd codes) each resolution choice allows, as in Android Auto's own table (ivh)
        private val RESOLUTION_SIZES = mapOf("720p" to setOf(1, 2, 6), "480p" to setOf(1))

        val NO_TELEMETRY_FLAGS = mapOf(
            "Performance__log_to_telemetry" to "false",
            "Performance__reduce_car_activity_logging_enabled" to "true",
            "Telemetry__high_volume_events_sampling_rate" to "0.0",
            "ConnectivityLogging__heartbeat_interval_ms" to DAY_MS,
            "ProjectionWindowManager__composition_to_transport_direct_telemetry_percent" to "0.0",
            "AudioDiagnosticsFeature__audio_stats_logging_period_milliseconds" to "0",
            "VideoDiagnosticsFeature__video_stats_logging_period_ms" to DAY_MS,
            "CarAppLibrary__use_no_op_latency_logger" to "true",
            "ClientAnrs__log_client_anrs" to "false",
        )

        // Google's privapp-permissions allowlist for Android Auto plus the SYSTEM_AUTOMOTIVE_PROJECTION role's
        // signature/internal permissions (Android 15 Pixel image), limited to what Android Auto 17.6 requests.
        // Runtime permissions aren't here: the user grants those, as on any phone.
        val SYSTEM_GRANTS = setOf(
            "ACTIVITY_EMBEDDING", "BLUETOOTH_PRIVILEGED", "CALL_PRIVILEGED", "CHANGE_COMPONENT_ENABLED_STATE",
            "COMPANION_APPROVE_WIFI_CONNECTIONS", "CONTROL_INCALL_EXPERIENCE", "DUMP", "ENTER_CAR_MODE_PRIORITIZED",
            "LOCAL_MAC_ADDRESS", "LOCATION_HARDWARE", "MANAGE_USB", "MODIFY_AUDIO_ROUTING", "MODIFY_DAY_NIGHT_MODE",
            "READ_PRIVILEGED_PHONE_STATE", "REQUEST_COMPANION_SELF_MANAGED", "START_ACTIVITIES_FROM_BACKGROUND",
            "UPDATE_APP_OPS_STATS",
            "ADD_ALWAYS_UNLOCKED_DISPLAY", "ADD_TRUSTED_DISPLAY", "ASSOCIATE_COMPANION_DEVICES", "CAPTURE_SECURE_VIDEO_OUTPUT",
            "CREATE_VIRTUAL_DEVICE", "RECEIVE_SENSITIVE_NOTIFICATIONS", "REQUEST_COMPANION_PROFILE_AUTOMOTIVE_PROJECTION",
            "TOGGLE_AUTOMOTIVE_PROJECTION",
        ).mapTo(HashSet()) { "android.permission.$it" }

        // The same role's runtime permissions: its microphone, location, nearby_devices and notifications sets plus
        // the single ones
        val ROLE_RUNTIME_GRANTS = listOf(
            "RECORD_AUDIO", "ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION", "BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT",
            "BLUETOOTH_SCAN", "NEARBY_WIFI_DEVICES", "POST_NOTIFICATIONS", "CALL_PHONE", "READ_CALENDAR",
            "READ_CALL_LOG", "READ_CONTACTS", "READ_PHONE_STATE", "RECEIVE_SMS", "SEND_SMS",
        ).map { "android.permission.$it" }

        // PackageManager.FLAG_PERMISSION_USER_SET, USER_FIXED and POLICY_FIXED (system API, not in the public SDK)
        const val USER_CHOICE_FLAGS = 1 or 2 or 4
    }
}
