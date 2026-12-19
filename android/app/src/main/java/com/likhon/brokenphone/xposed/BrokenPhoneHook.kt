package com.likhon.brokenphone.xposed

import com.likhon.brokenphone.protocol.ProtocolConstants
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Embedded Vector / LSPosed system_server hook (scope: android).
 *
 * 1) Pre-Emptive Mic Yield (AppOpsService):
 *    When ANY other Android app (Messenger, WhatsApp, Dialer, Voice Recorder, Chrome, Camera, etc.)
 *    starts OP_RECORD_AUDIO (code 27), synchronously tells BrokenPhone over 127.0.0.1:48899 to stop
 *    and release AudioRecord (<15ms, strict 35ms timeout) BEFORE the calling app touches the HAL.
 *    When finishOperation fires, notifies BrokenPhone asynchronously to auto-resume if PC still wants mic.
 *
 * 2) Android 14-16 Screen-Off Microphone FGS Exemption (ActiveServices):
 *    Allows ONLY com.likhon.brokenphone to start foregroundServiceType="microphone" while locked/background
 *    so Windows On-Demand mic activation works seamlessly when your phone sits locked on your desk.
 *
 * Safety invariant: every hook is isolated inside try/catch(Throwable) and never blocks > 40ms.
 */
class BrokenPhoneHook : IXposedHookLoadPackage {

    companion object {
        private const val TARGET_PKG = "com.likhon.brokenphone"
        private const val OP_RECORD_AUDIO = 27
        private const val OP_PHONE_CALL_MICROPHONE = 100
        private const val REASON_PROC_STATE_PERSISTENT = 10 // PowerExemptionManager.REASON_PROC_STATE_PERSISTENT
        private const val SIGCONT = 18
        private val asyncExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "BrokenPhoneHook-Async").apply { isDaemon = true }
        }
        @Volatile private var cachedTargetUid: Int = -1
        @Volatile private var lastUidResolveMs: Long = 0L
        @Volatile private var lastAlivePingMs: Long = 0L
    }

    private fun isTargetHansPkg(hansPkg: Any?): Boolean {
        if (hansPkg == null) return false
        return try {
            val pkg = XposedHelpers.callMethod(hansPkg, "getPkgName") as? String
            if (pkg == TARGET_PKG) {
                try {
                    val u = (XposedHelpers.callMethod(hansPkg, "getUid") as? Int) ?: -1
                    if (u > 10000) cachedTargetUid = u
                } catch (_: Throwable) {}
                true
            } else false
        } catch (_: Throwable) {
            false
        }
    }

    private fun isTargetUid(uid: Int): Boolean {
        if (uid <= 10000) return false
        if (cachedTargetUid > 10000 && uid == cachedTargetUid) return true
        val now = android.os.SystemClock.elapsedRealtime()
        if (cachedTargetUid <= 10000 || (now - lastUidResolveMs) > 60_000L) {
            lastUidResolveMs = now
            var resolved = -1
            try {
                val atCls = XposedHelpers.findClassIfExists("android.app.ActivityThread", null)
                val at = atCls?.let { XposedHelpers.callStaticMethod(it, "currentActivityThread") }
                val sysCtx = at?.let { XposedHelpers.callMethod(it, "getSystemContext") as? android.content.Context }
                resolved = sysCtx?.packageManager?.getPackageUid(TARGET_PKG, 0) ?: -1
            } catch (_: Throwable) {}
            if (resolved <= 10000) {
                try {
                    val agCls = XposedHelpers.findClassIfExists("android.app.AppGlobals", null)
                    val pm = agCls?.let { XposedHelpers.callStaticMethod(it, "getPackageManager") }
                    if (pm != null) {
                        resolved = (XposedHelpers.callMethod(pm, "getPackageUid", TARGET_PKG, 0L, 0) as? Int) ?: -1
                    }
                } catch (_: Throwable) {}
            }
            if (resolved > 10000) cachedTargetUid = resolved
        }
        return cachedTargetUid > 10000 && uid == cachedTargetUid
    }

    private fun isMicOp(code: Int): Boolean =
        code == OP_RECORD_AUDIO || code == OP_PHONE_CALL_MICROPHONE

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "android") return

        XposedBridge.log("BrokenPhoneHook: Initializing system_server hooks on Android SDK ${android.os.Build.VERSION.SDK_INT}")
        hookAppOpsService(lpparam.classLoader)
        hookActiveServices(lpparam.classLoader)
        hookFreezerExemption(lpparam.classLoader)
        hookClipboardService(lpparam.classLoader)
    }

    /**
     * 3) Android 10-16 Background Clipboard Sync Exemption (ClipboardService):
     *    Allows ONLY com.likhon.brokenphone to read the clipboard and receive
     *    OnPrimaryClipChangedListener callbacks while in the background or screen-off,
     *    and suppresses the repetitive "BrokenPhone pasted from your clipboard" toast.
     */
    private fun hookClipboardService(cl: ClassLoader) {
        try {
            val clipSvc = XposedHelpers.findClassIfExists("com.android.server.clipboard.ClipboardService", cl)
            if (clipSvc != null) {
                XposedBridge.hookAllMethods(clipSvc, "clipboardAccessAllowed", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (argsMatchTarget(param.args)) {
                                param.result = true
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - lastAlivePingMs > 25_000L) {
                                    lastAlivePingMs = now
                                    sendAsync("HOOK_ALIVE")
                                }
                            }
                        } catch (_: Throwable) {}
                    }
                })

                // Suppress "BrokenPhone pasted from your clipboard" spam toast on Android 13-16
                for (toastMethod in listOf("showAccessNotificationLocked", "notifyClipboardAccessLocked")) {
                    XposedBridge.hookAllMethods(clipSvc, toastMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                if (argsMatchTarget(param.args)) {
                                    param.result = null
                                }
                            } catch (_: Throwable) {}
                        }
                    })
                }
                XposedBridge.log("BrokenPhoneHook: ClipboardService background read & toast-suppression hooks active")
            }
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: ClipboardService hook skipped: $t")
        }
    }

    private fun argsMatchTarget(args: Array<Any?>?): Boolean {
        if (args == null) return false
        for (a in args) {
            when (a) {
                is String -> if (a == TARGET_PKG) return true
                is Int -> if (a > 10000 && isTargetUid(a)) return true
            }
        }
        return false
    }

    private fun hookAppOpsService(cl: ClassLoader) {
        try {
            val cls = XposedHelpers.findClass("com.android.server.appop.AppOpsService", cl)

            // startOperationImpl(IBinder token, int code, int uid, String packageName, ...)
            XposedBridge.hookAllMethods(cls, "startOperationImpl", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val args = param.args
                        if (args.size < 4) return
                        val code = (args[1] as? Int) ?: return
                        if (!isMicOp(code)) return
                        val pkg = args[3] as? String ?: return
                        handleOpStart(pkg)
                    } catch (_: Throwable) {
                    }
                }
            })

            // startProxyOperationImpl(IBinder clientId, int code, AttributionSource attr, ...)
            XposedBridge.hookAllMethods(cls, "startProxyOperationImpl", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val args = param.args
                        if (args.size < 3) return
                        val code = (args[1] as? Int) ?: return
                        if (!isMicOp(code)) return
                        val pkg = extractAttributionPackage(args[2]) ?: return
                        handleOpStart(pkg)
                    } catch (_: Throwable) {
                    }
                }
            })

            // finishOperationImpl(IBinder token, int code, int uid, String packageName, ...)
            XposedBridge.hookAllMethods(cls, "finishOperationImpl", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val args = param.args
                        if (args.size < 4) return
                        val code = (args[1] as? Int) ?: return
                        if (!isMicOp(code)) return
                        val pkg = args[3] as? String ?: return
                        if (pkg != TARGET_PKG && pkg.isNotBlank()) {
                            sendAsync("RESUME:$pkg")
                        }
                    } catch (_: Throwable) {
                    }
                }
            })

            // finishProxyOperationImpl(IBinder clientId, int code, AttributionSource attr, ...)
            XposedBridge.hookAllMethods(cls, "finishProxyOperationImpl", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val args = param.args
                        if (args.size < 3) return
                        val code = (args[1] as? Int) ?: return
                        if (!isMicOp(code)) return
                        val pkg = extractAttributionPackage(args[2]) ?: return
                        if (pkg != TARGET_PKG && pkg.isNotBlank()) {
                            sendAsync("RESUME:$pkg")
                        }
                    } catch (_: Throwable) {
                    }
                }
            })

            XposedBridge.log("BrokenPhoneHook: AppOpsService pre-emptive mic yield hooks active")
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: Failed hooking AppOpsService: $t")
        }
    }

    private fun handleOpStart(pkg: String) {
        if (pkg.isBlank()) return
        if (pkg == TARGET_PKG) {
            // Confirm hook liveness asynchronously when BrokenPhone itself touches OP_RECORD_AUDIO
            sendAsync("HOOK_ALIVE")
            return
        }
        // Synchronously wait up to 35ms for BrokenPhone to release AudioRecord before other app grabs HAL
        sendSyncYield("YIELD:$pkg")
    }

    private fun extractAttributionPackage(attrObj: Any?): String? {
        if (attrObj == null) return null
        return try {
            var cur: Any = attrObj
            repeat(4) {
                val next = XposedHelpers.callMethod(cur, "getNext") ?: return@repeat
                cur = next
            }
            (XposedHelpers.callMethod(cur, "getPackageName") as? String)
                ?: (XposedHelpers.callMethod(attrObj, "getPackageName") as? String)
        } catch (_: Throwable) {
            null
        }
    }

    private fun hookActiveServices(cl: ClassLoader) {
        try {
            val cls = XposedHelpers.findClass("com.android.server.am.ActiveServices", cl)

            XposedBridge.hookAllMethods(cls, "canAllowWhileInUsePermissionInFgsLocked", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        if (param.args.any { it == TARGET_PKG }) {
                            param.result = true
                        }
                    } catch (_: Throwable) {
                    }
                }
            })

            XposedBridge.hookAllMethods(cls, "canStartForegroundServiceLocked", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        if (param.args.any { it == TARGET_PKG }) {
                            param.result = true
                        }
                    } catch (_: Throwable) {
                    }
                }
            })

            XposedBridge.hookAllMethods(cls, "shouldAllowFgsWhileInUsePermissionLocked", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        if (param.args.isNotEmpty() && param.args[0] == TARGET_PKG) {
                            param.result = REASON_PROC_STATE_PERSISTENT
                        }
                    } catch (_: Throwable) {
                    }
                }
            })

            for (methodName in listOf(
                "shouldAllowFgsStartForegroundNoBindingCheckLocked",
                "shouldAllowFgsStartForegroundWithBindingCheckLocked"
            )) {
                XposedBridge.hookAllMethods(cls, methodName, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (param.args.any { it == TARGET_PKG }) {
                                param.result = REASON_PROC_STATE_PERSISTENT
                            }
                        } catch (_: Throwable) {
                        }
                    }
                })
            }

            XposedBridge.hookAllMethods(cls, "isBgFgsRestrictionEnabled", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val sr = param.args.firstOrNull() ?: return
                        val pkg = XposedHelpers.getObjectField(sr, "packageName") as? String
                        if (pkg == TARGET_PKG) {
                            param.result = false
                        }
                    } catch (_: Throwable) {
                    }
                }
            })

            XposedBridge.log("BrokenPhoneHook: ActiveServices screen-off microphone FGS hooks active")
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: Failed hooking ActiveServices: $t")
        }
    }

    /**
     * Prevents OxygenOS / ColorOS (HansCGroup / OplusHansManager / OplusHansImportance /
     * OplusHansProcessFreeze / OplusProxyWakeLock / OplusPartialWakeLockCheck / HansAppStateMachine)
     * AND AOSP CachedAppOptimizer from cgroup-v2-freezing com.likhon.brokenphone or proxying/dropping
     * its WakeLocks when the screen turns off in Standby or Deep Doze.
     */
    private fun hookFreezerExemption(cl: ClassLoader) {
        // 1) OxygenOS / ColorOS bottom cgroup v2 freezer gate: HansCGroup
        try {
            val hansCGroup = XposedHelpers.findClassIfExists("com.android.server.hans.freeze.HansCGroup", cl)
            if (hansCGroup != null) {
                XposedBridge.hookAllMethods(hansCGroup, "hansFreezeLocked", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val a0 = param.args.firstOrNull() ?: return
                            val isTarget = when (a0) {
                                is Int -> isTargetUid(a0) || (param.args.getOrNull(1) == TARGET_PKG)
                                else -> isTargetHansPkg(a0)
                            }
                            if (isTarget) param.result = false
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(hansCGroup, "freezeByCgroupV2", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (isTargetHansPkg(param.args.firstOrNull())) param.result = false
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(hansCGroup, "sendHansSignal", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val sig = (param.args.getOrNull(1) as? Int) ?: return
                            if (sig != SIGCONT && isTargetHansPkg(param.args.firstOrNull())) {
                                param.result = false
                            }
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.log("BrokenPhoneHook: HansCGroup cgroup-v2 anti-freeze hooks active")
            }
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: HansCGroup hook skipped: $t")
        }

        // 2) OxygenOS / ColorOS OplusHansImportance
        try {
            val hansImp = XposedHelpers.findClassIfExists("com.android.server.hans.OplusHansImportance", cl)
            if (hansImp != null) {
                for (m in listOf("isImportantPkg", "isHansImportantCase", "isHansImportantCaseLocked", "isExemptFreezeImApp")) {
                    XposedBridge.hookAllMethods(hansImp, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                if (isTargetHansPkg(param.args.firstOrNull())) param.result = true
                            } catch (_: Throwable) {}
                        }
                    })
                }
                XposedBridge.log("BrokenPhoneHook: OplusHansImportance hooks active")
            }
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: OplusHansImportance hook skipped: $t")
        }

        // 3) OxygenOS / ColorOS OplusHansManager + HansAppStateMachine + OplusHansRestriction + ProcessFreeze
        try {
            val hansMgr = XposedHelpers.findClassIfExists("com.android.server.am.OplusHansManager", cl)
            if (hansMgr != null) {
                XposedBridge.hookAllMethods(hansMgr, "isImportant", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (isTargetHansPkg(param.args.firstOrNull())) param.result = true
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(hansMgr, "tryProxyWakeLock", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (isTargetHansPkg(param.args.firstOrNull())) param.result = false
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(hansMgr, "hansFreeze", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val uid = (param.args.firstOrNull() as? Int) ?: return
                            if (isTargetUid(uid)) param.result = false
                        } catch (_: Throwable) {}
                    }
                })
                for (voidMethod in listOf("hansFreezeByViaSm", "enterSuperFreeze")) {
                    XposedBridge.hookAllMethods(hansMgr, voidMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val uid = (param.args.firstOrNull() as? Int) ?: return
                                if (isTargetUid(uid)) param.result = null
                            } catch (_: Throwable) {}
                        }
                    })
                }
                for (wlMethod in listOf("inCachedFreezeWhiteList", "isOnDeviceIdleWhitelist")) {
                    XposedBridge.hookAllMethods(hansMgr, wlMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                if (param.args.any { it == TARGET_PKG } ||
                                    ((param.args.firstOrNull() as? Int)?.let { isTargetUid(it) } == true)) {
                                    param.result = true
                                }
                            } catch (_: Throwable) {}
                        }
                    })
                }
                XposedBridge.log("BrokenPhoneHook: OplusHansManager anti-freeze & anti-wakelock-proxy hooks active")
            }

            val procFrz = XposedHelpers.findClassIfExists("com.android.server.am.OplusHansProcessFreeze", cl)
            if (procFrz != null) {
                for (m in listOf("freezeProcess", "retryFreezeProcess")) {
                    XposedBridge.hookAllMethods(procFrz, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val uid = (param.args.firstOrNull() as? Int) ?: return
                                if (isTargetUid(uid)) param.result = null
                            } catch (_: Throwable) {}
                        }
                    })
                }
                XposedBridge.log("BrokenPhoneHook: OplusHansProcessFreeze anti-freeze hooks active")
            }

            val frzMgrSvc = XposedHelpers.findClassIfExists("com.android.server.hans.OplusHansFreezeManagerService", cl)
            if (frzMgrSvc != null) {
                XposedBridge.hookAllMethods(frzMgrSvc, "isExemptedFromBgRestriction", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val uid = (param.args.firstOrNull() as? Int) ?: return
                            if (isTargetUid(uid)) param.result = true
                        } catch (_: Throwable) {}
                    }
                })
            }

            val hansSm = XposedHelpers.findClassIfExists("com.android.server.hans.states.HansAppStateMachine", cl)
            if (hansSm != null) {
                XposedBridge.hookAllMethods(hansSm, "isImportantForSM", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val hansPkg = XposedHelpers.getObjectField(param.thisObject, "mHansPkg") ?: return
                            if (isTargetHansPkg(hansPkg)) param.result = true
                        } catch (_: Throwable) {}
                    }
                })

                for (m in listOf("forceEnterFrozen", "forceTransitionRtoMnoImp")) {
                    XposedBridge.hookAllMethods(hansSm, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val hansPkg = XposedHelpers.getObjectField(param.thisObject, "mHansPkg") ?: return
                                if (isTargetHansPkg(hansPkg)) param.result = null
                            } catch (_: Throwable) {}
                        }
                    })
                }

                XposedBridge.log("BrokenPhoneHook: HansAppStateMachine LcdOff anti-freeze hooks active")
            }

            val hansRes = XposedHelpers.findClassIfExists("com.android.server.hans.OplusHansRestriction", cl)
            if (hansRes != null) {
                for (m in listOf("isInDozeAndWhiteApp", "isAllowNet")) {
                    XposedBridge.hookAllMethods(hansRes, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                if (param.args.any { it == TARGET_PKG } ||
                                    ((param.args.firstOrNull() as? Int)?.let { isTargetUid(it) } == true)) {
                                    param.result = true
                                }
                            } catch (_: Throwable) {}
                        }
                    })
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: OplusHans anti-freeze hook skipped: $t")
        }

        // 4) OxygenOS / ColorOS OplusProxyWakeLock & OplusPartialWakeLockCheck (never strip BrokenPhone WakeLocks!)
        try {
            val proxyWl = XposedHelpers.findClassIfExists("com.android.server.power.OplusProxyWakeLock", cl)
            if (proxyWl != null) {
                XposedBridge.hookAllMethods(proxyWl, "acquireProxyWakeLock", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (param.args.any { it == TARGET_PKG }) param.result = false
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(proxyWl, "proxyWakeLock", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            // Only hook void proxyWakeLock(int uid, int pid, String pkgName, boolean proxy) when proxy==true
                            if (param.args.size == 4 && param.args[3] == true) {
                                val uid = (param.args[0] as? Int) ?: -1
                                val pkg = param.args[2] as? String
                                if (pkg == TARGET_PKG || isTargetUid(uid)) {
                                    param.result = null
                                }
                            }
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(proxyWl, "createOrupdateWakeLockInfo", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            // createOrupdateWakeLockInfo(int uid, String pkg, boolean ..., int state) -> block UID_FROZEN (1)
                            val uid = (param.args.getOrNull(0) as? Int) ?: -1
                            val pkg = param.args.getOrNull(1) as? String
                            val state = (param.args.getOrNull(3) as? Int) ?: 0
                            if (state == 1 && (pkg == TARGET_PKG || isTargetUid(uid))) {
                                param.result = null
                            }
                        } catch (_: Throwable) {}
                    }
                })
                for (m in listOf("forceReleaseWakeLocksByPidUid", "froceReleaseWakeLockWithoutWorkSource")) {
                    XposedBridge.hookAllMethods(proxyWl, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val uid = (param.args.getOrNull(1) as? Int) ?: return
                                if (isTargetUid(uid)) param.result = null
                            } catch (_: Throwable) {}
                        }
                    })
                }
                XposedBridge.log("BrokenPhoneHook: OplusProxyWakeLock protection hooks active")
            }

            val partialChk = XposedHelpers.findClassIfExists("com.android.server.power.OplusPartialWakeLockCheck", cl)
            if (partialChk != null) {
                XposedBridge.hookAllMethods(partialChk, "ignoreCheck", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val wl = param.args.firstOrNull() ?: return
                            val pkg = XposedHelpers.getObjectField(wl, "mPackageName") as? String
                            if (pkg == TARGET_PKG) param.result = true
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(partialChk, "confirmWakelockRelease", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (param.args.firstOrNull() == TARGET_PKG) param.result = null
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.log("BrokenPhoneHook: OplusPartialWakeLockCheck exemption hooks active")
            }
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: OplusProxyWakeLock hook skipped: $t")
        }

        // 5) AOSP / Custom ROM CachedAppOptimizer (e.g. POCO X3 Pro / Project Infinity X)
        try {
            val optCls = XposedHelpers.findClassIfExists("com.android.server.am.CachedAppOptimizer", cl)
            if (optCls != null) {
                XposedBridge.hookAllMethods(optCls, "freezeAppAsyncInternalL", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val proc = param.args.firstOrNull() ?: return
                            val info = XposedHelpers.getObjectField(proc, "info") ?: return
                            val pkg = XposedHelpers.getObjectField(info, "packageName") as? String
                            if (pkg == TARGET_PKG) {
                                param.result = null
                            }
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.log("BrokenPhoneHook: AOSP CachedAppOptimizer anti-freeze hook active")
            }
        } catch (t: Throwable) {
            XposedBridge.log("BrokenPhoneHook: CachedAppOptimizer hook skipped: $t")
        }
    }

    private fun sendSyncYield(msg: String) {
        try {
            Socket().use { s ->
                s.tcpNoDelay = true
                s.connect(InetSocketAddress("127.0.0.1", ProtocolConstants.YIELD_IPC_PORT), 12)
                s.soTimeout = 35
                s.getOutputStream().write("$msg\n".toByteArray(Charsets.UTF_8))
                s.getOutputStream().flush()
                BufferedReader(InputStreamReader(s.getInputStream())).readLine()
            }
        } catch (_: Throwable) {
            // Connection refused (<0.2ms when BrokenPhone is off/idle) or timeout — never block system_server
        }
    }

    private fun sendAsync(msg: String) {
        asyncExecutor.execute {
            try {
                Socket().use { s ->
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress("127.0.0.1", ProtocolConstants.YIELD_IPC_PORT), 15)
                    s.soTimeout = 20
                    s.getOutputStream().write("$msg\n".toByteArray(Charsets.UTF_8))
                    s.getOutputStream().flush()
                }
            } catch (_: Throwable) {
            }
        }
    }
}
