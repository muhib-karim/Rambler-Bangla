package dev.jason.gboardpatches.extension.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/** Lock-free cached reflection utility for Gboard extension runtime hooks (Android API 26+ safe). */
public final class GboardReflect {
    private static final Object MISS = new Object();
    private static final Class<?>[] EMPTY_PARAMS = new Class<?>[0];
    private static final ConcurrentHashMap<Class<?>, ClassMeta> CACHE = new ConcurrentHashMap<>();

    private static final class ClassMeta {
        final ConcurrentHashMap<String, Object> fields = new ConcurrentHashMap<>();
        final ConcurrentHashMap<MethodKey, Object> methods = new ConcurrentHashMap<>();
    }

    private static final class MethodKey {
        final String name;
        final Class<?>[] params;
        final int hash;

        MethodKey(String name, Class<?>[] params) {
            this.name = name;
            this.params = params == null ? EMPTY_PARAMS : params;
            this.hash = 31 * name.hashCode() + Arrays.hashCode(this.params);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof MethodKey other)) return false;
            return hash == other.hash && name.equals(other.name) && Arrays.equals(params, other.params);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private GboardReflect() {}

    public static void clearCache() {
        CACHE.clear();
    }

    public static Class<?> classOrNull(String name, ClassLoader loader) {
        if (name == null || name.isEmpty()) return null;
        try {
            return loader != null ? Class.forName(name, false, loader) : Class.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ClassMeta metaFor(Class<?> owner) {
        ClassMeta meta = CACHE.get(owner);
        if (meta != null) return meta;
        ClassMeta created = new ClassMeta();
        ClassMeta existing = CACHE.putIfAbsent(owner, created);
        return existing != null ? existing : created;
    }

    public static Field findField(Class<?> owner, String fieldName) {
        if (owner == null || fieldName == null || fieldName.isEmpty()) return null;
        ClassMeta meta = metaFor(owner);
        Object cached = meta.fields.get(fieldName);
        if (cached != null) return cached == MISS ? null : (Field) cached;
        Field resolved = null;
        for (Class<?> cur = owner; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                resolved = cur.getDeclaredField(fieldName);
                resolved.setAccessible(true);
                break;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                resolved = null;
                break;
            }
        }
        meta.fields.putIfAbsent(fieldName, resolved != null ? resolved : MISS);
        return resolved;
    }

    public static Method findMethod(Class<?> owner, String methodName, Class<?>... paramTypes) {
        if (owner == null || methodName == null || methodName.isEmpty()) return null;
        Class<?>[] params = paramTypes == null || paramTypes.length == 0 ? EMPTY_PARAMS : paramTypes;
        ClassMeta meta = metaFor(owner);
        MethodKey key = new MethodKey(methodName, params);
        Object cached = meta.methods.get(key);
        if (cached != null) return cached == MISS ? null : (Method) cached;
        Method resolved = null;
        for (Class<?> cur = owner; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                resolved = cur.getDeclaredMethod(methodName, params);
                resolved.setAccessible(true);
                break;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
                resolved = null;
                break;
            }
        }
        meta.methods.putIfAbsent(key, resolved != null ? resolved : MISS);
        return resolved;
    }

    public static Object getField(Object target, String fieldName) {
        if (target == null) return null;
        Field field = findField(target.getClass(), fieldName);
        if (field == null) return null;
        try {
            return field.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean setField(Object target, String fieldName, Object value) {
        if (target == null) return false;
        Field field = findField(target.getClass(), fieldName);
        if (field == null) return false;
        try {
            field.set(target, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Object invoke(Object target, String methodName) {
        if (target == null) return null;
        Method method = findMethod(target.getClass(), methodName);
        if (method == null) return null;
        try {
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object invokeWith(Object target, String methodName, Class<?>[] paramTypes, Object... args) {
        if (target == null) return null;
        Method method = findMethod(target.getClass(), methodName, paramTypes);
        if (method == null) return null;
        try {
            return method.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
