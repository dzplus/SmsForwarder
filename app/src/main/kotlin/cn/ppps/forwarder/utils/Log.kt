package cn.ppps.forwarder.utils

import android.util.Log as AndroidLog

/** Log operational events only. No file sink, or serialization of Throwable messages. */
object Log {
    fun v(tag: String, message: String) { AndroidLog.v(tag, message) }
    fun d(tag: String, message: String) { AndroidLog.d(tag, message) }
    fun i(tag: String, message: String) { AndroidLog.i(tag, message) }
    fun w(tag: String, message: String) { AndroidLog.w(tag, message) }
    fun w(tag: String, throwable: Throwable) { w(tag, throwable.javaClass.simpleName) }
    fun w(tag: String, message: String, throwable: Throwable) { w(tag, "$message (${throwable.javaClass.simpleName})") }
    fun e(tag: String, message: String) { AndroidLog.e(tag, message) }
    fun e(tag: String, message: String, throwable: Throwable) { e(tag, "$message (${throwable.javaClass.simpleName})") }
}
