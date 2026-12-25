package com.gtnhrts.rts.addons.bees.model.source;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * Bounded, read-only reflection gateway. Every class, field and method must be present in the
 * immutable {@link Whitelist}; nothing outside it is ever loaded or resolved. No setter-like
 * method, no {@code setAccessible}, no field write and no constructor invocation exists here.
 * Failures are converted to stable diagnostics (102 for missing/type/failure, 110 for refusal).
 */
public final class BeeReflectionAccess {

    private static final Pattern CLASS_NAME = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+");
    private static final Pattern MEMBER_NAME = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Pattern FORBIDDEN_METHOD = Pattern.compile("(?i)(?:set|write|remove|clear|delete|kill|drop|insert|put|open|click|use).*");
    private static final int MAX_DETAIL = 150;

    public enum Outcome {
        OK,
        MISSING,
        DENIED,
        FAILED
    }

    /** Result of one whitelisted read; non-OK outcomes always carry a 102 or 110 diagnostic. */
    public record ReadResult<T>(Outcome outcome, T value, BeeDiagnostic diagnostic) {

        public ReadResult {
            Objects.requireNonNull(outcome, "outcome");
            if (outcome == Outcome.OK && diagnostic != null) {
                throw new IllegalArgumentException("an OK result carries no diagnostic");
            }
            if (outcome != Outcome.OK && diagnostic == null) {
                throw new IllegalArgumentException("a non-OK result must carry a diagnostic");
            }
        }

        public static <T> ReadResult<T> ok(T value) {
            return new ReadResult<>(Outcome.OK, value, null);
        }

        public boolean ok() {
            return outcome == Outcome.OK;
        }

        public boolean denied() {
            return outcome == Outcome.DENIED;
        }

        public T orElse(T fallback) {
            return outcome == Outcome.OK ? value : fallback;
        }
    }

    /** Immutable whitelist of class, field and method-with-arity names. */
    public static final class Whitelist {

        private final Set<String> classes;
        private final Map<String, Set<String>> fields;
        private final Map<String, Set<String>> methods;

        private Whitelist(Builder builder) {
            this.classes = Collections.unmodifiableSet(new TreeSet<>(builder.classes));
            Map<String, Set<String>> fieldCopy = new TreeMap<>();
            for (Map.Entry<String, Set<String>> entry : builder.fields.entrySet()) {
                fieldCopy.put(entry.getKey(), Collections.unmodifiableSet(new TreeSet<>(entry.getValue())));
            }
            this.fields = Collections.unmodifiableMap(fieldCopy);
            Map<String, Set<String>> methodCopy = new TreeMap<>();
            for (Map.Entry<String, Set<String>> entry : builder.methods.entrySet()) {
                methodCopy.put(entry.getKey(), Collections.unmodifiableSet(new TreeSet<>(entry.getValue())));
            }
            this.methods = Collections.unmodifiableMap(methodCopy);
        }

        public static Builder builder() {
            return new Builder();
        }

        public boolean allowsClass(String className) {
            return className != null && classes.contains(className);
        }

        public boolean allowsField(String className, String fieldName) {
            Set<String> names = fields.get(className);
            return names != null && names.contains(fieldName);
        }

        public boolean allowsMethod(String className, String methodName, int arity) {
            Set<String> names = methods.get(className);
            return names != null && names.contains(methodName + "/" + arity);
        }

        public Set<String> classes() {
            return classes;
        }

        public static final class Builder {
            private final Set<String> classes = new LinkedHashSet<>();
            private final Map<String, Set<String>> fields = new LinkedHashMap<>();
            private final Map<String, Set<String>> methods = new LinkedHashMap<>();

            private Builder() {
            }

            public Builder allowClass(String className) {
                classes.add(requireClass(className));
                return this;
            }

            public Builder allowField(String className, String fieldName) {
                String checkedClass = requireClass(className);
                requireMember(fieldName, "field");
                classes.add(checkedClass);
                fields.computeIfAbsent(checkedClass, key -> new LinkedHashSet<>()).add(fieldName);
                return this;
            }

            public Builder allowMethod(String className, String methodName, int arity) {
                String checkedClass = requireClass(className);
                requireMember(methodName, "method");
                if (FORBIDDEN_METHOD.matcher(methodName).matches()) {
                    throw new IllegalArgumentException("write/action-like methods are forbidden in whitelist: " + methodName);
                }
                if (arity < 0 || arity > 4) {
                    throw new IllegalArgumentException("arity must be in [0, 4]");
                }
                classes.add(checkedClass);
                methods.computeIfAbsent(checkedClass, key -> new LinkedHashSet<>()).add(methodName + "/" + arity);
                return this;
            }

            public Whitelist build() {
                return new Whitelist(this);
            }

            private static String requireClass(String name) {
                Objects.requireNonNull(name, "className");
                if (name.length() > 200 || !CLASS_NAME.matcher(name).matches()) {
                    throw new IllegalArgumentException("invalid whitelist class name");
                }
                return name;
            }

            private static void requireMember(String name, String kind) {
                Objects.requireNonNull(name, kind + "Name");
                if (name.length() > 80 || !MEMBER_NAME.matcher(name).matches()) {
                    throw new IllegalArgumentException("invalid whitelist " + kind + " name");
                }
            }
        }
    }

    private final ClassLoader loader;
    private final Whitelist whitelist;
    private final BooleanSupplier mainThread;

    public BeeReflectionAccess(ClassLoader loader, Whitelist whitelist, BooleanSupplier mainThread) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.whitelist = Objects.requireNonNull(whitelist, "whitelist");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
    }

    public Whitelist whitelist() {
        return whitelist;
    }

    public boolean onMainThread() {
        try {
            return mainThread.getAsBoolean();
        } catch (Throwable failure) {
            return false;
        }
    }

    /** Loads without initialization, but only after the class name passes the whitelist. */
    public ReadResult<Class<?>> loadClass(String className) {
        Objects.requireNonNull(className, "className");
        if (!whitelist.allowsClass(className)) {
            return denied("classNotWhitelisted:" + className);
        }
        if (!onMainThread()) {
            return denied("reflectionOffMainThread");
        }
        try {
            return ReadResult.ok(Class.forName(className, false, loader));
        } catch (ClassNotFoundException | LinkageError missing) {
            return missing("classUnavailable:" + className);
        } catch (SecurityException refused) {
            return denied("classLoadRefused:" + className);
        } catch (Throwable failure) {
            return failed("classLoadFailed:" + className);
        }
    }

    public ReadResult<Object> readStaticField(String className, String fieldName) {
        Objects.requireNonNull(className, "className");
        Objects.requireNonNull(fieldName, "fieldName");
        if (!whitelist.allowsField(className, fieldName)) {
            return denied("fieldNotWhitelisted:" + className + "#" + fieldName);
        }
        if (!onMainThread()) {
            return denied("reflectionOffMainThread");
        }
        ReadResult<Class<?>> loaded = loadClass(className);
        if (!loaded.ok()) {
            return propagate(loaded);
        }
        try {
            Field field = loaded.value().getField(fieldName);
            if (!Modifier.isStatic(field.getModifiers())) {
                return failed("fieldNotStatic:" + fieldName);
            }
            return ReadResult.ok(field.get(null));
        } catch (NoSuchFieldException | IllegalAccessException absent) {
            return missing("fieldUnavailable:" + className + "#" + fieldName);
        } catch (SecurityException refused) {
            return denied("fieldReadRefused:" + fieldName);
        } catch (Throwable failure) {
            return failed("fieldReadFailed:" + fieldName);
        }
    }

    public ReadResult<Object> readField(Object target, String className, String fieldName) {
        Objects.requireNonNull(className, "className");
        Objects.requireNonNull(fieldName, "fieldName");
        if (!whitelist.allowsField(className, fieldName)) {
            return denied("fieldNotWhitelisted:" + className + "#" + fieldName);
        }
        if (!onMainThread()) {
            return denied("reflectionOffMainThread");
        }
        if (target == null) {
            return missing("fieldTargetMissing:" + fieldName);
        }
        ReadResult<Class<?>> loaded = loadClass(className);
        if (!loaded.ok()) {
            return propagate(loaded);
        }
        if (!loaded.value().isInstance(target)) {
            return failed("fieldTargetTypeMismatch:" + fieldName);
        }
        try {
            Field field = loaded.value().getField(fieldName);
            if (Modifier.isStatic(field.getModifiers())) {
                return failed("fieldNotInstance:" + fieldName);
            }
            return ReadResult.ok(field.get(target));
        } catch (NoSuchFieldException | IllegalAccessException absent) {
            return missing("fieldUnavailable:" + className + "#" + fieldName);
        } catch (SecurityException refused) {
            return denied("fieldReadRefused:" + fieldName);
        } catch (Throwable failure) {
            return failed("fieldReadFailed:" + fieldName);
        }
    }

    public ReadResult<Object> invoke(Object target, String className, String methodName,
            Class<?>[] parameterTypes, Object... arguments) {
        Objects.requireNonNull(className, "className");
        Objects.requireNonNull(methodName, "methodName");
        Objects.requireNonNull(parameterTypes, "parameterTypes");
        Objects.requireNonNull(arguments, "arguments");
        if (parameterTypes.length != arguments.length) {
            throw new IllegalArgumentException("parameterTypes and arguments length mismatch");
        }
        for (Class<?> parameterType : parameterTypes) {
            Objects.requireNonNull(parameterType, "parameterType");
        }
        if (!whitelist.allowsMethod(className, methodName, parameterTypes.length)) {
            return denied("methodNotWhitelisted:" + className + "#" + methodName + "/" + parameterTypes.length);
        }
        if (!onMainThread()) {
            return denied("reflectionOffMainThread");
        }
        if (target == null) {
            return missing("methodTargetMissing:" + methodName);
        }
        ReadResult<Class<?>> loaded = loadClass(className);
        if (!loaded.ok()) {
            return propagate(loaded);
        }
        if (!loaded.value().isInstance(target)) {
            return failed("methodTargetTypeMismatch:" + methodName);
        }
        try {
            Method method = loaded.value().getMethod(methodName, parameterTypes);
            if (Modifier.isStatic(method.getModifiers())) {
                return failed("methodNotInstance:" + methodName);
            }
            return ReadResult.ok(method.invoke(target, arguments));
        } catch (NoSuchMethodException absent) {
            return missing("methodUnavailable:" + className + "#" + methodName);
        } catch (SecurityException refused) {
            return denied("methodInvokeRefused:" + methodName);
        } catch (InvocationTargetException failedTarget) {
            return failed("methodThrew:" + methodName);
        } catch (Throwable failure) {
            return failed("methodInvokeFailed:" + methodName);
        }
    }

    public ReadResult<Object> invokeNoArg(Object target, String className, String methodName) {
        return invoke(target, className, methodName, new Class<?>[0]);
    }

    public ReadResult<Object> invokeStatic(String className, String methodName,
            Class<?>[] parameterTypes, Object... arguments) {
        Objects.requireNonNull(className, "className");
        Objects.requireNonNull(methodName, "methodName");
        Objects.requireNonNull(parameterTypes, "parameterTypes");
        Objects.requireNonNull(arguments, "arguments");
        if (parameterTypes.length != arguments.length) {
            throw new IllegalArgumentException("parameterTypes and arguments length mismatch");
        }
        if (!whitelist.allowsMethod(className, methodName, parameterTypes.length)) {
            return denied("methodNotWhitelisted:" + className + "#" + methodName + "/" + parameterTypes.length);
        }
        if (!onMainThread()) {
            return denied("reflectionOffMainThread");
        }
        ReadResult<Class<?>> loaded = loadClass(className);
        if (!loaded.ok()) {
            return propagate(loaded);
        }
        try {
            Method method = loaded.value().getMethod(methodName, parameterTypes);
            if (!Modifier.isStatic(method.getModifiers())) {
                return failed("methodNotStatic:" + methodName);
            }
            return ReadResult.ok(method.invoke(null, arguments));
        } catch (NoSuchMethodException absent) {
            return missing("methodUnavailable:" + className + "#" + methodName);
        } catch (SecurityException refused) {
            return denied("methodInvokeRefused:" + methodName);
        } catch (InvocationTargetException failedTarget) {
            return failed("methodThrew:" + methodName);
        } catch (Throwable failure) {
            return failed("methodInvokeFailed:" + methodName);
        }
    }

    public ReadResult<Object> invokeStaticNoArg(String className, String methodName) {
        return invokeStatic(className, methodName, new Class<?>[0]);
    }

    private static <T> ReadResult<T> denied(String detail) {
        return new ReadResult<>(Outcome.DENIED, null,
                BeeDiagnostics.of(BeeDiagnostics.REFLECTION_REFUSED, clip(detail)));
    }

    private static <T> ReadResult<T> missing(String detail) {
        return new ReadResult<>(Outcome.MISSING, null,
                BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, clip(detail)));
    }

    private static <T> ReadResult<T> failed(String detail) {
        return new ReadResult<>(Outcome.FAILED, null,
                BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, clip(detail)));
    }

    private static <T> ReadResult<T> propagate(ReadResult<?> source) {
        BeeDiagnostic diagnostic = source.diagnostic();
        return new ReadResult<>(source.outcome(), null, diagnostic);
    }

    private static String clip(String detail) {
        Objects.requireNonNull(detail, "detail");
        return detail.length() <= MAX_DETAIL ? detail : detail.substring(0, MAX_DETAIL);
    }
}
