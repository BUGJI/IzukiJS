package com.benton.izukijs.remote

import org.json.JSONArray
import org.json.JSONObject

/**
 * 设置的脱敏 / 回写规则。
 *
 * - 读取：密钥字段统一变成 `***`，空值保持空串；
 * - 写入：值为 `***` 的字段直接丢弃，避免把掩码当成新密钥写回。
 */
object RemoteSettingsJson {

    fun maskObject(value: JSONObject): JSONObject = JSONObject().apply {
        value.keys().forEach { key -> put(key, maskValue(key, value.opt(key))) }
    }

    /**
     * 把回写的 `***` 合并回当前值。
     *
     * 不能简单删除掩码字段：通知渠道是数组，删除 token 后用整段覆盖会把原 token 清空。
     * 数组按索引合并；渠道增删时调用方应显式提供完整对象。
     */
    fun mergeMaskedObject(incoming: JSONObject, current: JSONObject): JSONObject = JSONObject().apply {
        incoming.keys().forEach { key ->
            val child = incoming.opt(key)
            when {
                child is String && child == "***" -> put(key, current.opt(key) ?: "")
                child is JSONObject -> put(
                    key,
                    mergeMaskedObject(child, current.optJSONObject(key) ?: JSONObject()),
                )

                child is JSONArray -> put(
                    key,
                    mergeMaskedArray(child, current.optJSONArray(key)),
                )

                else -> put(key, child ?: JSONObject.NULL)
            }
        }
    }

    /** 只保留真正发生变化的顶层字段，避免「只回写 ***」也触发高危确认。 */
    fun changedFields(merged: JSONObject, current: JSONObject): JSONObject = JSONObject().apply {
        merged.keys().forEach { key ->
            if (!jsonEquals(merged.opt(key), current.opt(key))) {
                put(key, merged.opt(key) ?: JSONObject.NULL)
            }
        }
    }

    private fun maskValue(key: String, value: Any?): Any? = when {
        RemoteSettingsMetadata.isSecret(key) -> {
            if (value == null || value.toString().isEmpty()) "" else "***"
        }

        value is JSONObject -> maskObject(value)
        value is JSONArray -> JSONArray().apply {
            for (index in 0 until value.length()) {
                put(maskValue(key, value.opt(index)))
            }
        }

        else -> value ?: JSONObject.NULL
    }

    private fun mergeMaskedArray(incoming: JSONArray, current: JSONArray?): JSONArray =
        JSONArray().apply {
            for (index in 0 until incoming.length()) {
                val child = incoming.opt(index)
                when {
                    child is String && child == "***" -> put(current?.opt(index) ?: "")
                    child is JSONObject -> put(
                        mergeMaskedObject(
                            child,
                            current?.optJSONObject(index) ?: JSONObject(),
                        ),
                    )

                    child is JSONArray -> put(
                        mergeMaskedArray(child, current?.optJSONArray(index)),
                    )

                    else -> put(child ?: JSONObject.NULL)
                }
            }
        }

    private fun jsonEquals(left: Any?, right: Any?): Boolean = when {
        left is JSONObject && right is JSONObject -> {
            val leftKeys = buildSet { left.keys().forEach { add(it) } }
            val rightKeys = buildSet { right.keys().forEach { add(it) } }
            leftKeys == rightKeys && leftKeys.all { key ->
                jsonEquals(left.opt(key), right.opt(key))
            }
        }

        left is JSONArray && right is JSONArray -> {
            left.length() == right.length() &&
                (0 until left.length()).all { index ->
                    jsonEquals(left.opt(index), right.opt(index))
                }
        }

        else -> left?.toString() == right?.toString()
    }
}
