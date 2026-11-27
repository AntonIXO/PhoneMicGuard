package io.github.dopoil.phonemicguard.hook

import android.app.Application
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Pure Java reflection helpers without any legacy XposedHelpers dependency.
 */
object ReflectUtil {

    fun findClassOrNull(className: String, classLoader: ClassLoader?): Class<*>? {
        return runCatching {
            if (classLoader != null) {
                Class.forName(className, false, classLoader)
            } else {
                Class.forName(className)
            }
        }.getOrNull()
    }

    fun callNoArg(target: Any, methodName: String): Any? {
        val method = findMethodInHierarchy(target.javaClass, methodName) ?: return null
        method.isAccessible = true
        return method.invoke(target)
    }

    fun getFieldValue(target: Any, fieldName: String): Any? {
        val field = findFieldInHierarchy(target.javaClass, fieldName) ?: return null
        field.isAccessible = true
        return field.get(target)
    }

    fun getBooleanField(target: Any, fieldName: String): Boolean? {
        val field = findFieldInHierarchy(target.javaClass, fieldName) ?: return null
        field.isAccessible = true
        return field.getBoolean(target)
    }

    fun getIntField(target: Any, fieldName: String): Int? {
        val field = findFieldInHierarchy(target.javaClass, fieldName) ?: return null
        field.isAccessible = true
        return field.getInt(target)
    }

    fun currentApplication(): Application? {
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val method = atClass.getDeclaredMethod("currentApplication")
            method.isAccessible = true
            method.invoke(null) as? Application
        }.getOrNull()
    }

    private fun findMethodInHierarchy(clazz: Class<*>, methodName: String): Method? {
        var cur: Class<*>? = clazz
        while (cur != null) {
            runCatching { return cur.getDeclaredMethod(methodName) }
            cur = cur.superclass
        }
        return null
    }

    private fun findFieldInHierarchy(clazz: Class<*>, fieldName: String): Field? {
        var cur: Class<*>? = clazz
        while (cur != null) {
            runCatching { return cur.getDeclaredField(fieldName) }
            cur = cur.superclass
        }
        return null
    }
}
