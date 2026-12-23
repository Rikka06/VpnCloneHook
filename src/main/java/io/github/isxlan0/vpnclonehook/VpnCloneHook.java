// Copyright (c) 2026 RikkaX | https://github.com/Rikka06/VpnCloneHook
// PolyForm Noncommercial License 1.0.0 (noncommercial only; no resale or commercial use)
package io.github.isxlan0.vpnclonehook;

import android.net.LinkProperties;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.ProxyInfo;
import android.net.RouteInfo;
import android.os.Binder;
import android.os.Handler;
import android.os.UserManager;
import android.util.Log;
import android.util.SparseArray;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps owner (user 0) VPN UID ranges synced with alive clone profiles without overriding clone VPNs. */
public final class VpnCloneHook extends XposedModule {
    private static final String TAG = "VpnCloneHook";
    private static final Set<Integer> runningCloneVpns = ConcurrentHashMap.newKeySet();
    private static volatile Object vpnManagerService;

    private Field mVpnsField;
    private Field mHandlerField;
    private Field mVmsUserManagerField;

    private Field mUserIdField;
    private Field mVpnUserManagerField;
    private Field mConfigField;
    private Field mNetworkCapabilitiesField;
    private Field mNetworkAgentField;
    private Field mLockdownField;
    private Field allowedAppsField;
    private Field disallowedAppsField;

    private Constructor<?> ncBuilderCtor;
    private Method ncBuilderBuildMethod;
    private Method isCloneProfileMethod;
    private Method getUserInfoMethod;
    private Method getAliveUsersMethod;
    private Method isRunningLockedMethod;
    private Method createRangesMethod;
    private Method uidRangesForUserMethod;
    private Method doSendCapsMethod;
    private Method setVpnForcedLockedMethod;
    private Method setUidsMethod;

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        try {
            install(param.getClassLoader());
            log(Log.INFO, TAG, "VPN clone hooks ready (API " + getApiVersion() + ")");
        } catch (Throwable error) {
            log(Log.ERROR, TAG, "VPN clone hook install failed", error);
            throw new RuntimeException(error);
        }
    }

    private void install(ClassLoader loader) throws Exception {
        Class<?> vmsClass = Class.forName("com.android.server.VpnManagerService", false, loader);
        Class<?> vpnClass = Class.forName("com.android.server.connectivity.Vpn", false, loader);
        Class<?> vpnConfigClass = Class.forName("com.android.internal.net.VpnConfig", false, loader);
        Class<?> networkAgentClass = Class.forName("android.net.NetworkAgent", false, loader);
        Class<?> userInfoClass = Class.forName("android.content.pm.UserInfo", false, loader);
        Class<?> ncBuilderClass = Class.forName("android.net.NetworkCapabilities$Builder", false, loader);

        mVpnsField = field(vmsClass, "mVpns");
        mHandlerField = field(vmsClass, "mHandler");
        mVmsUserManagerField = field(vmsClass, "mUserManager");

        mUserIdField = field(vpnClass, "mUserId");
        mVpnUserManagerField = field(vpnClass, "mUserManager");
        mConfigField = field(vpnClass, "mConfig");
        mNetworkCapabilitiesField = field(vpnClass, "mNetworkCapabilities");
        mNetworkAgentField = field(vpnClass, "mNetworkAgent");
        mLockdownField = field(vpnClass, "mLockdown");
        allowedAppsField = field(vpnConfigClass, "allowedApplications");
        disallowedAppsField = field(vpnConfigClass, "disallowedApplications");

        ncBuilderCtor = ncBuilderClass.getDeclaredConstructor(NetworkCapabilities.class);
        ncBuilderCtor.setAccessible(true);
        ncBuilderBuildMethod = method(ncBuilderClass, "build");
        isCloneProfileMethod = method(userInfoClass, "isCloneProfile");
        getUserInfoMethod = method(UserManager.class, "getUserInfo", int.class);
        getAliveUsersMethod = method(UserManager.class, "getAliveUsers");
        isRunningLockedMethod = method(vpnClass, "isRunningLocked");
        createRangesMethod = method(vpnClass, "createUserAndRestrictedProfilesRanges", int.class, List.class, List.class);
        uidRangesForUserMethod = method(vpnClass, "uidRangesForUser", int.class, Set.class);
        doSendCapsMethod = method(vpnClass, "doSendNetworkCapabilities", networkAgentClass, NetworkCapabilities.class);
        setVpnForcedLockedMethod = method(vpnClass, "setVpnForcedLocked", boolean.class);
        setUidsMethod = method(ncBuilderClass, "setUids", Set.class);

        for (Constructor<?> ctor : vmsClass.getDeclaredConstructors()) {
            hook(ctor).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
                Object result = chain.proceed();
                vpnManagerService = chain.getThisObject();
                return result;
            });
        }

        hook(createRangesMethod).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
            Object result = chain.proceed();
            if (Integer.valueOf(0).equals(chain.getArgs().get(0)) && result instanceof Set && !runningCloneVpns.isEmpty()) {
                @SuppressWarnings("unchecked")
                Set<Object> ranges = (Set<Object>) result;
                for (Integer cloneId : runningCloneVpns) {
                    Collection<?> excluded = (Collection<?>) uidRangesForUserMethod.invoke(chain.getThisObject(), cloneId, ranges);
                    if (excluded != null && !excluded.isEmpty()) ranges.removeAll(excluded);
                }
            }
            return result;
        });

        // Android 17 blocks clones from reaching owner loopback HttpProxy; clear it when TUN already carries default routes.
        Method makeLinkProperties = method(vpnClass, "makeLinkProperties");
        hook(makeLinkProperties).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
            Object result = chain.proceed();
            Object vpn = chain.getThisObject();
            if (mUserIdField.getInt(vpn) == 0 && result instanceof LinkProperties) {
                LinkProperties lp = (LinkProperties) result;
                ProxyInfo proxy = lp.getHttpProxy();
                UserManager um = (UserManager) mVpnUserManagerField.get(vpn);
                if (proxy != null && isLoopbackHost(proxy.getHost()) && hasDefaultRoute(lp) && hasAliveCloneUser(um)) {
                    lp.setHttpProxy(null);
                    log(Log.INFO, TAG, "Cleared owner VPN loopback HttpProxy " + proxy.getHost() + ":" + proxy.getPort());
                }
            }
            return result;
        });

        Method updateState = method(vpnClass, "updateState", NetworkInfo.DetailedState.class, String.class);
        hook(updateState).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
            Object result = chain.proceed();
            Object vpn = chain.getThisObject();
            int userId = mUserIdField.getInt(vpn);
            if (userId != 0) {
                UserManager um = (UserManager) mVpnUserManagerField.get(vpn);
                NetworkInfo.DetailedState state = (NetworkInfo.DetailedState) chain.getArgs().get(0);
                if (state == NetworkInfo.DetailedState.CONNECTED) {
                    if (isCloneUser(um, userId) && runningCloneVpns.add(userId)) {
                        scheduleOwnerRefresh("clone-vpn-connected:" + userId, false);
                    }
                } else if (state == NetworkInfo.DetailedState.DISCONNECTED || state == NetworkInfo.DetailedState.FAILED) {
                    clearCloneVpn(userId, "clone-vpn-stopped");
                }
            }
            return result;
        });

        Method onUserStopped = method(vpnClass, "onUserStopped");
        hook(onUserStopped).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
            Object result = chain.proceed();
            clearCloneVpn(mUserIdField.getInt(chain.getThisObject()), "clone-user-stopped");
            return result;
        });

        // Covers normal disconnect, app crash/kill, and reset paths even if updateState is bypassed.
        for (String exitMethod : new String[]{"cleanupVpnStateLocked", "agentDisconnect"}) {
            Method m = method(vpnClass, exitMethod);
            hook(m).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
                Object result = chain.proceed();
                clearCloneVpn(mUserIdField.getInt(chain.getThisObject()), "clone-" + exitMethod);
                return result;
            });
        }

        // Stock Vpn.onUserAdded/onUserRemoved only refresh for restricted profiles, not clone profiles.
        Method onUserAdded = method(vpnClass, "onUserAdded", int.class);
        hook(onUserAdded).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
            Object result = chain.proceed();
            Object vpn = chain.getThisObject();
            int addedUserId = (Integer) chain.getArgs().get(0);
            if (mUserIdField.getInt(vpn) == 0 && addedUserId != 0) {
                UserManager um = (UserManager) mVpnUserManagerField.get(vpn);
                if (isCloneUser(um, addedUserId)) {
                    scheduleOwnerRefresh("clone-user-added:" + addedUserId, false);
                }
            }
            return result;
        });

        Method onUserRemoved = method(vpnClass, "onUserRemoved", int.class);
        hook(onUserRemoved).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
            Object result = chain.proceed();
            Object vpn = chain.getThisObject();
            int removedUserId = (Integer) chain.getArgs().get(0);
            if (mUserIdField.getInt(vpn) == 0 && removedUserId != 0) {
                runningCloneVpns.remove(removedUserId);
                scheduleOwnerRefresh("clone-user-removed:" + removedUserId, false);
            }
            return result;
        });

        // Refresh per-app allowed/disallowed UIDs when a package changes inside a clone after VPN connect.
        for (String name : new String[]{"onPackageAdded", "onPackageRemoved"}) {
            Method pkgHook = method(vmsClass, name, String.class, int.class, boolean.class);
            hook(pkgHook).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
                Object result = chain.proceed();
                Object svc = chain.getThisObject();
                vpnManagerService = svc;
                int uid = (Integer) chain.getArgs().get(1);
                int userId = uid >= 0 ? uid / 100000 : -1;
                if (userId > 0) {
                    UserManager um = (UserManager) mVmsUserManagerField.get(svc);
                    if (isCloneUser(um, userId)) {
                        scheduleOwnerRefresh(name + ":" + userId + ":" + chain.getArgs().get(0), true);
                    }
                }
                return result;
            });
        }
    }

    private void clearCloneVpn(int userId, String reason) throws Exception {
        if (userId != 0 && runningCloneVpns.remove(userId)) {
            scheduleOwnerRefresh(reason + ":" + userId, false);
        }
    }

    private boolean isCloneUser(UserManager um, int userId) throws Exception {
        if (um == null || userId <= 0) return false;
        long token = Binder.clearCallingIdentity();
        try {
            Object info = getUserInfoMethod.invoke(um, userId);
            return info != null && Boolean.TRUE.equals(isCloneProfileMethod.invoke(info));
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private boolean hasAliveCloneUser(UserManager um) throws Exception {
        if (um == null) return false;
        long token = Binder.clearCallingIdentity();
        try {
            @SuppressWarnings("unchecked")
            List<Object> users = (List<Object>) getAliveUsersMethod.invoke(um);
            if (users == null) return false;
            for (Object info : users) {
                if (info != null && Boolean.TRUE.equals(isCloneProfileMethod.invoke(info))) return true;
            }
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean hasDefaultRoute(LinkProperties lp) {
        for (RouteInfo route : lp.getRoutes()) {
            if (route.isDefaultRoute()) return true;
        }
        return false;
    }

    private static boolean isLoopbackHost(String host) {
        return host != null && ("localhost".equalsIgnoreCase(host) || host.startsWith("127.")
                || "::1".equals(host) || "[::1]".equals(host));
    }

    private void scheduleOwnerRefresh(String reason, boolean onlyPerApp) throws Exception {
        Object svc = vpnManagerService;
        if (svc == null) return;
        Handler handler = (Handler) mHandlerField.get(svc);
        // Post to VpnManagerService's handler so callers release clone Vpn.this before locking mVpns -> owner Vpn.this.
        handler.post(() -> {
            try {
                refreshOwnerVpn(svc, reason, onlyPerApp);
            } catch (Throwable error) {
                log(Log.ERROR, TAG, "Refresh failed (" + reason + ")", error);
            }
        });
    }

    private void refreshOwnerVpn(Object svc, String reason, boolean onlyPerApp) throws Exception {
        SparseArray<?> vpns = (SparseArray<?>) mVpnsField.get(svc);
        synchronized (vpns) {
            Object ownerVpn = vpns.get(0);
            if (ownerVpn == null) return;
            synchronized (ownerVpn) {
                if (!Boolean.TRUE.equals(isRunningLockedMethod.invoke(ownerVpn))) return;
                Object cfg = mConfigField.get(ownerVpn);
                NetworkCapabilities nc = (NetworkCapabilities) mNetworkCapabilitiesField.get(ownerVpn);
                if (cfg == null || nc == null) return;
                @SuppressWarnings("unchecked")
                List<String> allowed = (List<String>) allowedAppsField.get(cfg);
                @SuppressWarnings("unchecked")
                List<String> disallowed = (List<String>) disallowedAppsField.get(cfg);
                if (onlyPerApp && empty(allowed) && empty(disallowed)) return;
                @SuppressWarnings("unchecked")
                Set<Object> uids = (Set<Object>) createRangesMethod.invoke(ownerVpn, 0, allowed, disallowed);
                Object builder = ncBuilderCtor.newInstance(nc);
                setUidsMethod.invoke(builder, uids);
                NetworkCapabilities updated = (NetworkCapabilities) ncBuilderBuildMethod.invoke(builder);
                mNetworkCapabilitiesField.set(ownerVpn, updated);
                Object agent = mNetworkAgentField.get(ownerVpn);
                if (agent != null) doSendCapsMethod.invoke(ownerVpn, agent, updated);
                if (mLockdownField.getBoolean(ownerVpn)) setVpnForcedLockedMethod.invoke(ownerVpn, true);
                log(Log.INFO, TAG, "Refreshed owner VPN UID ranges (" + reason + ")");
            }
        }
    }

    private static boolean empty(List<String> list) {
        return list == null || list.isEmpty();
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Method method(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        Method m = type.getDeclaredMethod(name, params);
        m.setAccessible(true);
        return m;
    }
}
